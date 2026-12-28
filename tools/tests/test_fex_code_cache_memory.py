import unittest
from pathlib import Path

PATCHES = Path(__file__).resolve().parents[1] / "fex/patches"


def added(name, path):
    """The lines a patch leaves in a file, context included."""
    patch = next(PATCHES.glob(name)).read_text(encoding="utf-8")
    part = next(p for p in patch.split("diff --git ")[1:] if p.splitlines()[0].endswith("b/" + path))
    return [line[1:].strip() for line in part.splitlines() if line[:1] in ("+", " ") and line[:3] != "+++"]


class DiskCacheIndexTest(unittest.TestCase):
    lines = added("0064-*.patch", "FEXCore/Source/Interface/Core/DiskCache.cpp")

    def test_a_damaged_entry_does_not_hide_the_ones_behind_it(self):
        start = self.lines.index("void IndexedDB::ListEntries(bool& FoundMetadata) {")
        check = next(i for i, line in enumerate(self.lines[start:], start) if line.startswith("if (!Record->Valid()"))
        body = self.lines[check:self.lines.index("}", check)]
        self.assertIn("++Offset;", body)
        self.assertEqual(body[-1], "continue;")

    def test_startup_keeps_only_where_an_entry_is(self):
        self.assertIn("Listed.push_back({Record->Common.hash, EntryOffset});", self.lines)
        self.assertIn("std::sort(Listed.begin(), Listed.end());", self.lines)


class DiskCacheWriterTest(unittest.TestCase):
    lines = added("0065-*.patch", "FEXCore/Source/Interface/Core/DiskCache.cpp")

    def test_the_index_is_written_after_what_it_points_to(self):
        self.assertIn(
            "const bool Stored = CacheFOZSize >= 0 && CacheFOZ.Append(CacheData) && IndexFOZ.Append(IndexData);", self.lines
        )

    def test_nothing_waits_once_the_queue_is_empty(self):
        self.assertIn("if (--Self->QueuedStores == 0 || Self->PendingStoresSize >= STORE_BATCH_SIZE) {", self.lines)
        self.assertLess(
            self.lines.index("++QueuedStores;"),
            next(i for i, line in enumerate(self.lines) if line.startswith("Writer->QueueWork(fextl::make_unique<CacheStoreWorkItem>(")),
        )


class OldCodeBufferTest(unittest.TestCase):
    def test_both_ways_into_the_jit_wait_for_a_switch(self):
        lines = added("0066-*.patch", "Source/Windows/ARM64EC/Module.S")
        starts = [i for i, line in enumerate(lines) if line.startswith("stlrb w16, [x17]")]
        self.assertEqual(len(starts), 2)
        for start in starts:
            code = [line.split("//")[0].strip() for line in lines[start:start + 6]]
            self.assertEqual(
                code, ["stlrb w16, [x17]", "ldr x16, [x17, #0x20]", "add x16, x16, #4", "1:", "ldar w17, [x16]", "cbnz w17, 1b"]
            )

    def test_a_thread_is_looked_at_again_after_its_switch_is_set(self):
        lines = added("0066-*.patch", "Source/Windows/ARM64EC/Module.cpp")
        start = lines.index("__atomic_store_n(Switch, 1, __ATOMIC_SEQ_CST);")
        self.assertEqual(
            lines[start + 1:start + 4],
            [
                "__atomic_thread_fence(__ATOMIC_SEQ_CST);",
                "if (!InJIT()) {",
                "OldCodeBuffer = CTX->MoveToLatestCodeBuffer(Thread);",
            ],
        )

    def test_the_caller_is_not_expected_outside_of_its_own_callback(self):
        # Wine sets InSyscallCallback on the caller of every memory notification.
        lines = added("0066-*.patch", "Source/Windows/ARM64EC/Module.cpp")
        self.assertIn("if (!CTX->HasOldCodeBuffers() || Self.Area->InSimulation) {", lines)


if __name__ == "__main__":
    unittest.main()
