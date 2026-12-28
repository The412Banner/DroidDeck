"""Reading a session back after a wake stops while the memory the request keeps free is still there."""
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

PRELOAD = Path(__file__).resolve().parents[1] / "linuxfs/preload"

PROGRAM = r"""
#include "zram.c"
#include <pthread.h>
#include <stdio.h>
#include <time.h>

static void put(const char *path, const char *text) {
    FILE *f = fopen(path, "w");
    fputs(text, f);
    fclose(f);
}

static void step(const char *name, const char *request, const char *later, const char *free_kb) {
    unsigned long want;
    char text[200];
    if (free_kb) {
        snprintf(text, sizeof(text), "MemTotal: 16000000 kB\nMemFree: %s kB\nMemAvailable: 9000000 kB\n", free_kb);
        put(ZR_MEMINFO, text);
    } else {
        remove(ZR_MEMINFO);
    }
    put(ZR_CTL, request);
    zr_mode(&want);
    if (later) put(ZR_CTL, later);
    printf("%s %d\n", name, zr_may_read());
}

static unsigned long next_piece;

static void *take_the_last_piece(void *unused) {
    usleep(100000);
    __atomic_store_n(&next_piece, 1, __ATOMIC_RELEASE);
    return unused;
}

static void await_room(const char *name, const char *free_kb) {
    struct timespec from, to;
    char text[200];
    remove(ZR_MEMINFO);
    if (free_kb) {
        snprintf(text, sizeof(text), "MemTotal: 16000000 kB\nMemFree: %s kB\n", free_kb);
        put(ZR_MEMINFO, text);
    }
    clock_gettime(CLOCK_MONOTONIC, &from);
    int waited = zr_await_room(0, &next_piece, 1);
    clock_gettime(CLOCK_MONOTONIC, &to);
    long ms = (to.tv_sec - from.tv_sec) * 1000 + (to.tv_nsec - from.tv_nsec) / 1000000;
    printf("%s %d\n", name, waited == 0 ? 0 : ms >= ZR_ROOM_WAIT && ms < 3 * ZR_ROOM_WAIT ? 1 : -1);
    if (zr_await_room(ZR_ROOM_WAIT, &next_piece, 1) != ZR_ROOM_WAIT) printf("%s waits-again\n", name);
}

int main(void) {
    zr_paths();
    zr_page = 4096;
    step("room", "0 2000000", NULL, "2000000");
    step("full", "0 2000000", NULL, "1999999");
    step("no-limit", "0", NULL, "1000");
    step("withdrawn", "0 2000000", "2 0", "9000000");
    step("unreadable", "0 2000000", NULL, NULL);
    await_room("enough", "98304");
    await_room("too-little", "98303");
    pthread_t other;
    pthread_create(&other, NULL, take_the_last_piece, NULL);
    int waited = zr_await_room(0, &next_piece, 1);
    pthread_join(other, NULL);
    printf("last-piece-taken %d\n", waited > 0 && waited < ZR_ROOM_WAIT);
    printf("none-left %d\n", zr_await_room(0, &next_piece, 1));
    next_piece = 0;
    await_room("unknown", NULL);
    return 0;
}
"""


@unittest.skipUnless(sys.platform == "linux" and shutil.which("cc"), "needs Linux preload headers and cc")
class ZramReadBackTest(unittest.TestCase):
    def test_the_memory_a_request_and_a_wake_leave_free(self):
        with tempfile.TemporaryDirectory() as tmp:
            binary = Path(tmp) / "read-back"
            subprocess.run(["cc", "-O2", "-w", "-pthread", "-I", str(PRELOAD),
                            '-DZR_CTL="%s/ctl"' % tmp, '-DZR_MEMINFO="%s/meminfo"' % tmp,
                            "-x", "c", "-", str(PRELOAD / "memspill.c"), "-o", str(binary), "-ldl"], input=PROGRAM, text=True, check=True)
            done = subprocess.run([str(binary)], check=True, timeout=10, stdout=subprocess.PIPE, text=True)
        self.assertEqual({"room": "1", "full": "0", "no-limit": "1", "withdrawn": "0", "unreadable": "1",
                          "enough": "0", "too-little": "1", "unknown": "0", "last-piece-taken": "1", "none-left": "0"},
                         dict(line.split() for line in done.stdout.splitlines()))


if __name__ == "__main__":
    unittest.main()
