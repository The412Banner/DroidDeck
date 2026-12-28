import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

PATCH = Path(__file__).resolve().parents[1] / "fex/patches/0067-FEXUnixLib-Map-the-code-cache-above-Wine-s-area.patch"

HARNESS = r"""
#include <cstdint>
#include <cstdio>
#include <vector>
using uintptr = uint64_t;
struct Range { uintptr Start, End; };
static std::vector<Range> Used;
static uintptr KernelChoice;
static bool OldKernel;
#define PROT_READ 1
#define MAP_SHARED 1
#define MAP_NORESERVE 0x4000
#define MAP_FIXED_NOREPLACE 0x100000
#define MAP_FAILED ((void*)-1)
static const Range* Overlap(uintptr Start, uint64_t Size) {
  for (auto& R : Used) {
    if (Start < R.End && Start + Size > R.Start) return &R;
  }
  return nullptr;
}
static void* mmap(void* Address, uint64_t Size, int, int, int, int) {
  uintptr Start = (uintptr)Address;
  if (Start && Overlap(Start, Size)) {
    if (!OldKernel) return MAP_FAILED;
    Start = 0;
  }
  if (!Start) {
    if (!KernelChoice) return MAP_FAILED;
    Start = KernelChoice;
    while (auto R = Overlap(Start, Size)) Start = R->Start - Size;
  }
  Used.push_back({Start, Start + Size});
  return (void*)Start;
}
static int munmap(void* Address, uint64_t Size) {
  for (size_t i = Used.size(); i-- > 0;) {
    if (Used[i].Start == (uintptr)Address && Used[i].End == Used[i].Start + Size) { Used.erase(Used.begin() + i); return 0; }
  }
  return -1;
}
@FUNCTION@
int main(int argc, char** argv) {
  uint64_t Size;
  sscanf(argv[1], "%lx", &Size);
  sscanf(argv[2], "%lx", &KernelChoice);
  OldKernel = argv[3][0] == '1';
  for (int i = 4; i + 1 < argc; i += 2) {
    Range R;
    sscanf(argv[i], "%lx", &R.Start);
    sscanf(argv[i + 1], "%lx", &R.End);
    Used.push_back(R);
  }
  const size_t Before = Used.size();
  const auto Address = (unsigned long)MapFileAboveWine(Size, 3);
  printf("%lx", Address);
  for (size_t i = Before; i < Used.size(); i++) printf(" %lx", Used[i].Start);
}
"""

GAME = (0x6FF6D00000, 0x6FFFF7C000)
LIBRARIES = (0x7080000000, 0x708F9F2000)
TOP = (0x7E80000000, 0x8000000000)
CACHE = 8 << 30


@unittest.skipUnless(shutil.which("g++"), "needs a C++ compiler")
class CacheMappingTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        added = "\n".join(line[1:] for line in PATCH.read_text().splitlines() if re.match(r"\+(?!\+\+ )", line))
        function = re.search(r"^static void\* MapFileAboveWine\(.*?^}", added, re.S | re.M).group(0)
        cls.directory = tempfile.TemporaryDirectory()
        source = Path(cls.directory.name) / "map.cpp"
        source.write_text(HARNESS.replace("@FUNCTION@", function))
        cls.program = str(source.with_suffix(""))
        subprocess.run(["g++", "-std=c++20", "-o", cls.program, str(source)], check=True)

    @classmethod
    def tearDownClass(cls):
        cls.directory.cleanup()

    def place(self, kernel_choice, *used, size=CACHE, old_kernel=False):
        """The address returned, and the addresses of all mappings left."""
        args = [self.program, f"{size:x}", f"{kernel_choice:x}", "1" if old_kernel else "0"]
        for start, end in used:
            args += [f"{start:x}", f"{end:x}"]
        out = subprocess.run(args, check=True, capture_output=True, text=True).stdout
        address, *left = (int(value, 16) for value in out.split())
        return address, left

    def test_a_place_below_the_game_is_given_up_for_free_space_above(self):
        address, left = self.place(0x6DF6D00000, GAME, LIBRARIES, TOP)
        self.assertGreaterEqual(address, LIBRARIES[1])
        self.assertLessEqual(address + CACHE, TOP[0])
        self.assertEqual(left, [address])

    def test_a_place_above_the_game_is_kept(self):
        self.assertEqual(self.place(0x7AC8000000, GAME, TOP), (0x7AC8000000, [0x7AC8000000]))
        self.assertEqual(self.place(0x7F1234000000, GAME), (0x7F1234000000, [0x7F1234000000]))

    def test_the_first_place_is_kept_when_there_is_none_above(self):
        self.assertEqual(self.place(0x6DF6D00000, GAME, (0x7000000000, 0x8000000000)), (0x6DF6D00000, [0x6DF6D00000]))

    def test_a_kernel_that_only_takes_hints_leaves_nothing_behind(self):
        address, left = self.place(0x6DF6D00000, GAME, LIBRARIES, TOP, old_kernel=True)
        self.assertGreaterEqual(address, LIBRARIES[1])
        self.assertEqual(left, [address])

    def test_a_kernel_that_only_takes_hints_keeps_the_first_place_when_there_is_none_above(self):
        used = (GAME, (0x7000000000, 0x8000000000))
        self.assertEqual(self.place(0x6DF6D00000, *used, old_kernel=True), (0x6DF6D00000, [0x6DF6D00000]))

    def test_a_small_file_stays_where_the_kernel_put_it(self):
        self.assertEqual(self.place(0x6FF0000000, GAME, size=14 << 20), (0x6FF0000000, [0x6FF0000000]))

    def test_a_failed_mapping_is_passed_on(self):
        self.assertEqual(self.place(0, GAME)[1], [])


if __name__ == "__main__":
    unittest.main()
