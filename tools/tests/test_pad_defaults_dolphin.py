import contextlib
import fcntl
import importlib.machinery
import importlib.util
import io
import multiprocessing
import os
from pathlib import Path
import select
import subprocess
import tempfile
import unittest
from unittest import mock

REPO = Path(__file__).resolve().parents[2]
SCRIPT = REPO / "tools/linuxfs/overlay/usr/local/bin/droiddeck-pad-defaults"

UNPACKER = """#!/bin/sh
echo "$*" >> "{log}"
[ -e "{broken}" ] && exit 1
mkdir -p AppDir/usr/share/dolphin-emu/Sys/GC
echo font > AppDir/usr/share/dolphin-emu/Sys/GC/font_western.bin
ln -s AppDir squashfs-root
[ ! -e "{partial}" ]
"""


class DolphinData(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory(prefix="droiddeck-dolphin-test-")
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.image = self.root / "dolphin.AppImage"
        self.image.write_text('#!/bin/sh\necho started >> "%s"\n' % (self.root / "started"))
        self.image.chmod(0o755)
        self.log = self.root / "unpacked"
        self.broken = self.root / "broken"
        tool = self.root / "droiddeck-fex"
        self.partial = self.root / "partial"
        tool.write_text(UNPACKER.format(log=self.log, broken=self.broken, partial=self.partial))
        tool.chmod(0o755)
        self.data = self.root / "share/dolphin-emu"
        self.data.parent.mkdir()
        self.script = self.load()

    def load(self):
        loader = importlib.machinery.SourceFileLoader("pad_defaults_dolphin", str(SCRIPT))
        module = importlib.util.module_from_spec(importlib.util.spec_from_loader(loader.name, loader))
        loader.exec_module(module)
        module.DOLPHIN_APPIMAGE = str(self.image)
        module.DOLPHIN_DATA = str(self.data)
        module.DOLPHIN_REFUSED = str(self.data) + ".refused"
        module.APPIMAGE_TOOL = str(self.root / "droiddeck-fex")
        return module

    def run_passes(self, count):
        with contextlib.redirect_stdout(io.StringIO()) as out:
            for _ in range(count):
                self.script.dolphin_data()
        return out.getvalue()

    def unpacks(self):
        return self.log.read_text().splitlines() if self.log.exists() else []

    def test_the_data_is_unpacked_once_without_starting_the_program(self):
        self.run_passes(3)
        self.assertEqual((self.data / "Sys/GC/font_western.bin").read_text(), "font\n")
        self.assertEqual(self.unpacks(), ["extract " + str(self.image)])
        self.assertFalse((self.root / "started").exists())

    def test_an_image_that_cannot_be_unpacked_is_tried_once(self):
        self.broken.touch()
        out = self.run_passes(3)
        self.assertEqual(len(self.unpacks()), 1)
        self.assertEqual(out.count("could not unpack"), 1)
        self.assertFalse(self.data.exists())

    def test_a_failed_unpack_never_replaces_the_data(self):
        self.run_passes(1)
        self.image.write_text(self.image.read_text() + "updated\n")
        self.partial.touch()
        (self.data / "kept").touch()
        out = self.run_passes(3)
        self.assertEqual(len(self.unpacks()), 2)
        self.assertEqual(out.count("could not unpack"), 1)
        self.assertTrue((self.data / "kept").exists())

    def test_a_folder_that_cannot_hold_the_data_stops_before_unpacking(self):
        self.data.parent.rmdir()
        self.data.parent.touch()
        self.assertEqual(self.run_passes(3).count("failed"), 1)
        self.assertEqual(self.unpacks(), [])
        self.data.parent.unlink()
        self.data.parent.mkdir()
        self.run_passes(2)
        self.assertEqual(len(self.unpacks()), 1)
        self.assertTrue((self.data / "Sys/GC/font_western.bin").is_file())

    def test_an_unpacker_that_could_not_start_is_tried_again(self):
        with mock.patch.object(subprocess, "Popen", side_effect=BlockingIOError(11, "Resource temporarily unavailable")):
            self.assertEqual(self.run_passes(3).count("failed"), 1)
        self.run_passes(2)
        self.assertEqual(len(self.unpacks()), 1)
        self.assertTrue((self.data / "Sys/GC/font_western.bin").is_file())

    def test_an_image_replaced_while_another_program_unpacks_is_the_one_recorded(self):
        flock = fcntl.flock

        def replaced(lock, how):
            flock(lock, how)
            os.utime(self.image, (1000, 1000))

        with mock.patch.object(fcntl, "flock", replaced):
            self.run_passes(1)
        self.run_passes(1)
        self.assertEqual(len(self.unpacks()), 1)
        self.assertTrue((self.data / ".droiddeck-from").read_text().endswith(":1000"))

    def test_an_unpacker_left_behind_keeps_the_next_program_waiting(self):
        os.mkfifo(self.root / "go")
        slow = self.root / "slow"
        slow.write_text('#!/bin/sh\nread x <"%s"\n' % (self.root / "go"))
        slow.chmod(0o755)
        self.script.APPIMAGE_TOOL = str(slow)
        lock = os.open(self.data.parent, os.O_RDONLY | os.O_DIRECTORY)
        fcntl.flock(lock, fcntl.LOCK_EX)
        unpacker = self.script.start_dolphin_unpacker(str(self.root), lock)
        os.close(lock)
        later = os.open(self.data.parent, os.O_RDONLY | os.O_DIRECTORY)
        self.addCleanup(os.close, later)
        with self.assertRaises(BlockingIOError):
            fcntl.flock(later, fcntl.LOCK_EX | fcntl.LOCK_NB)
        (self.root / "go").write_text("\n")
        unpacker.wait()
        fcntl.flock(later, fcntl.LOCK_EX | fcntl.LOCK_NB)

    def test_the_old_data_returns_when_the_new_data_cannot_be_put_in_place(self):
        self.run_passes(1)
        (self.data / "kept").touch()
        os.utime(self.image, (1000, 1000))
        rename = os.rename

        def refuse_the_new(source, target):
            if target == str(self.data) and "squashfs-root" in source:
                raise OSError("no room")
            return rename(source, target)

        with mock.patch.object(os, "rename", refuse_the_new):
            self.assertEqual(self.run_passes(3).count("failed"), 1)
        self.assertEqual(len(self.unpacks()), 2)
        self.assertTrue((self.data / "kept").exists())
        self.script.refuse_dolphin(None)
        self.run_passes(1)
        self.assertFalse((self.data / "kept").exists())
        self.assertEqual([self.data], list(self.data.parent.iterdir()))

    def test_a_later_program_tries_again_after_the_new_data_could_not_be_put_in_place(self):
        self.run_passes(1)
        (self.data / "kept").touch()
        os.utime(self.image, (1000, 1000))
        for name in (".droiddeck-from", None):
            with self.subTest(name=name):
                unpacks = len(self.unpacks())
                refused = mock.patch.object(self.script, "place_dolphin_data", side_effect=OSError(28, "No space left on device"))
                if name:
                    opened = open

                    def full(path, how="r", *more):
                        if how == "w" and str(path).endswith(name):
                            raise OSError(28, "No space left on device")
                        return opened(path, how, *more)

                    refused = mock.patch("builtins.open", full)
                with refused:
                    self.run_passes(3)
                self.assertEqual(len(self.unpacks()), unpacks + 1)
                self.assertTrue((self.data / "kept").exists())
                self.script = self.load()
        self.run_passes(2)
        self.assertEqual(len(self.unpacks()), 4)
        self.assertFalse((self.data / "kept").exists())

    def test_what_a_stopped_program_left_behind_is_cleared_and_unpacked_again(self):
        left = self.data.parent / ".dolphin-data-left"
        (left / "squashfs-root").mkdir(parents=True)
        self.run_passes(1)
        self.assertEqual(len(self.unpacks()), 1)
        self.assertEqual([self.data], list(self.data.parent.iterdir()))

    def test_the_old_data_a_stopped_program_had_set_aside_is_put_back(self):
        self.run_passes(1)
        (self.data / "kept").touch()
        os.utime(self.image, (1000, 1000))
        left = self.data.parent / ".dolphin-data-left"
        left.mkdir()
        self.data.rename(left / "old")
        self.broken.touch()
        self.run_passes(1)
        self.assertTrue((self.data / "kept").exists())
        self.assertFalse(left.exists())
        self.script.refuse_dolphin(None)
        self.broken.unlink()
        self.run_passes(1)
        self.assertFalse((self.data / "kept").exists())
        self.assertTrue((self.data / "Sys/GC/font_western.bin").is_file())

    def test_the_only_copy_of_the_data_outlives_a_failed_return(self):
        self.run_passes(1)
        (self.data / "kept").touch()
        os.utime(self.image, (1000, 1000))
        rename = os.rename

        def refuse_the_data(source, target):
            if target == str(self.data):
                raise OSError("no room")
            return rename(source, target)

        with mock.patch.object(os, "rename", refuse_the_data):
            self.run_passes(2)
        self.assertFalse(self.data.exists())
        self.run_passes(1)
        self.assertTrue((self.data / "kept").exists())
        self.assertEqual(len(self.unpacks()), 2)
        self.assertEqual(list(self.data.parent.glob(".dolphin-data-*")), [])

    def test_what_a_stopped_program_left_behind_is_cleared_beside_current_data(self):
        self.run_passes(1)
        left = self.data.parent / ".dolphin-data-left"
        (left / "old").mkdir(parents=True)
        self.run_passes(1)
        self.assertEqual(len(self.unpacks()), 1)
        self.assertEqual([self.data], list(self.data.parent.iterdir()))

    def test_room_is_made_before_a_stopped_unpack_is_recorded(self):
        refuse = self.script.refuse_dolphin
        left = []

        def recorded(stamp, **how):
            left.extend(self.data.parent.glob(".dolphin-data-*"))
            refuse(stamp, **how)

        def stopped(unpacker):
            unpacker.wait()
            raise subprocess.TimeoutExpired("unpack", 1)

        self.script.refuse_dolphin = recorded
        with mock.patch.object(self.script, "dolphin_unpacked", stopped):
            self.run_passes(1)
        self.assertTrue(self.script.refused_dolphin(self.script.dolphin_stamp()))
        self.assertEqual(left, [])

    def test_a_program_goes_on_when_another_ones_unpacker_never_ends(self):
        work = self.data.parent / ".dolphin-data-left"
        work.mkdir()
        lock = os.open(self.data.parent, os.O_RDONLY | os.O_DIRECTORY)
        fcntl.flock(lock, fcntl.LOCK_EX)
        self.script.DOLPHIN_WAIT_SECONDS = 0.2
        self.assertEqual(self.run_passes(1), "")
        self.assertEqual(self.unpacks(), [])
        self.assertTrue(work.exists())
        os.close(lock)
        self.run_passes(1)
        self.assertEqual(len(self.unpacks()), 1)
        self.assertEqual([self.data], list(self.data.parent.iterdir()))

    def test_nothing_a_failed_unpacker_started_goes_on(self):
        alive, release = os.pipe()
        self.addCleanup(os.close, alive)
        failing = self.root / "failing"
        failing.write_text("#!/bin/sh\nsleep 300 &\nexit 1\n")
        failing.chmod(0o755)
        self.script.APPIMAGE_TOOL = str(failing)
        start = subprocess.Popen
        with mock.patch.object(subprocess, "Popen", lambda *args, pass_fds=(), **options: start(*args, pass_fds=(release, *pass_fds), **options)):
            out = self.run_passes(1)
        os.close(release)
        self.assertEqual(out.count("could not unpack"), 1)
        self.assertEqual(select.select([alive], [], [], 30)[0], [alive])

    def test_data_is_unpacked_once_the_unpacker_can_start(self):
        tool = self.script.APPIMAGE_TOOL
        self.script.APPIMAGE_TOOL = str(self.root / "missing")
        self.assertIn("unpacking its data failed", self.run_passes(1))
        self.script.APPIMAGE_TOOL = tool
        self.run_passes(1)
        self.assertTrue((self.data / "Sys/GC/font_western.bin").is_file())

    def test_an_unpack_that_takes_too_long_is_not_repeated(self):
        alive, release = os.pipe()
        self.addCleanup(os.close, alive)
        slow = self.root / "slow"
        slow.write_text('#!/bin/sh\necho "$*" >> "%s"\nsleep 300 &\nwait\n' % self.log)
        slow.chmod(0o755)
        self.script.APPIMAGE_TOOL = str(slow)
        self.script.DOLPHIN_UNPACK_SECONDS = 2
        start = subprocess.Popen
        with mock.patch.object(subprocess, "Popen", lambda *args, pass_fds=(), **options: start(*args, pass_fds=(release, *pass_fds), **options)):
            out = self.run_passes(3)
        os.close(release)
        self.assertEqual(out.count("unpacking its data failed"), 1)
        self.assertEqual(len(self.unpacks()), 1)
        self.assertEqual(select.select([alive], [], [], 30)[0], [alive])

    def test_an_image_that_cannot_be_unpacked_is_not_tried_by_later_programs(self):
        self.broken.touch()
        self.run_passes(1)
        self.script = self.load()
        self.assertEqual(self.run_passes(2), "")
        self.assertEqual(len(self.unpacks()), 1)
        self.broken.unlink()
        self.script.refuse_dolphin(None)
        self.script = self.load()
        self.run_passes(2)
        self.assertEqual(len(self.unpacks()), 2)
        self.assertTrue((self.data / "Sys/GC/font_western.bin").is_file())
        self.assertEqual([self.data], list(self.data.parent.iterdir()))

    def test_a_second_program_waits_for_the_data_the_first_one_unpacks(self):
        busy, go = self.root / "busy", self.root / "go"
        os.mkfifo(busy)
        os.mkfifo(go)
        slow = self.root / "slow"
        slow.write_text('#!/bin/sh\necho >"%s"\nread x <"%s"\nexec "%s" "$@"\n' % (busy, go, self.script.APPIMAGE_TOOL))
        slow.chmod(0o755)
        first, second = self.load(), self.load()
        first.APPIMAGE_TOOL = str(slow)

        def later():
            second.dolphin_data()
            os._exit(0 if (self.data / "Sys/GC/font_western.bin").is_file() else 1)

        with contextlib.redirect_stdout(io.StringIO()):
            programs = [multiprocessing.get_context("fork").Process(target=target) for target in (first.dolphin_data, later)]
            programs[0].start()
            busy.read_text()
            programs[1].start()
            go.write_text("\n")
            for program in programs:
                program.join()
        self.assertEqual([program.exitcode for program in programs], [0, 0])
        self.assertEqual(len(self.unpacks()), 1)

    def test_a_refusal_by_another_program_counts_after_an_earlier_one(self):
        self.broken.touch()
        self.run_passes(1)
        os.utime(self.image, (1000, 1000))
        other = self.load()
        with contextlib.redirect_stdout(io.StringIO()):
            other.dolphin_data()
        self.run_passes(1)
        self.assertEqual(len(self.unpacks()), 2)

    def test_loading_the_script_sets_nothing_up(self):
        with contextlib.redirect_stdout(io.StringIO()) as out:
            self.script = self.load()
        self.assertEqual(out.getvalue(), "")
        self.assertEqual(self.unpacks(), [])

    def test_a_replaced_image_is_tried_again(self):
        self.broken.touch()
        self.run_passes(2)
        self.broken.unlink()
        os.utime(self.image, (1000, 1000))
        self.run_passes(2)
        self.assertEqual(len(self.unpacks()), 2)
        self.assertTrue((self.data / "Sys/GC/font_western.bin").is_file())

    def test_an_updated_image_replaces_the_data(self):
        self.run_passes(1)
        (self.data / "stale").touch()
        os.utime(self.image, (1000, 1000))
        self.run_passes(1)
        self.assertFalse((self.data / "stale").exists())
        self.assertEqual(len(self.unpacks()), 2)


if __name__ == "__main__":
    unittest.main()
