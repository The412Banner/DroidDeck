from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest

from tools.tests.test_dxvk_keyed_mutex import pre_image

ROOT = Path(__file__).resolve().parents[2]
PATCH = ROOT / 'tools/dxvk/patches/0019-keep-unused-chunk-memory-small.patch'
TARGET = 'src/dxvk/dxvk_memory.cpp'
MIB = 1 << 20

HARNESS = '''
#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
typedef uint64_t VkDeviceSize;
enum { VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT = 2 };
struct Device { bool unified; bool isUnifiedMemoryArchitecture() const { return unified; } };

int main(int argc, char** argv) {
  Device device = { atoi(argv[1]) != 0 }, *m_device = &device;
  struct { uint32_t properties; } allocationInfo = { atoi(argv[2]) ? 2u : 0u };
  struct { VkDeviceSize nextChunkSize, maxChunkSize; } selectedPool = { strtoull(argv[3], nullptr, 10), 256u << 20 }, &pool = selectedPool;
  struct { struct { VkDeviceSize memoryAllocated; } stats; } type = { { strtoull(argv[4], nullptr, 10) } };
  VkDeviceSize size = strtoull(argv[5], nullptr, 10), maxChunkSize = 256u << 20;
  uint32_t minResourcesPerChunk = allocationInfo.properties ? 3u : 4u;
@RULE@
  if (size * minResourcesPerChunk > maxChunkSize) {
    printf("0 %llu", (unsigned long long) pool.nextChunkSize);
    return 0;
  }
  VkDeviceSize desiredSize = selectedPool.nextChunkSize;
  while (desiredSize < size * minResourcesPerChunk)
    desiredSize *= 2u;
@GROWTH@
  printf("%llu %llu", (unsigned long long) desiredSize, (unsigned long long) pool.nextChunkSize);
}
'''


@unittest.skipUnless(shutil.which('c++'), 'needs a C++ compiler')
class ChunkMemoryTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        temporary = tempfile.TemporaryDirectory()
        cls.addClassCleanup(temporary.cleanup)
        tree = Path(temporary.name)
        (tree / 'src/dxvk').mkdir(parents=True)
        target = tree / TARGET
        target.write_text(pre_image(PATCH))
        subprocess.run(['git', 'apply', '--unsafe-paths', '--directory', str(tree), str(PATCH)], check=True, cwd=tree)
        code = target.read_text()
        rule = re.search(r'      if \(m_device->isUnifiedMemoryArchitecture\(\)\) \{.*?\n      \}\n', code, re.S)
        growth = re.search(r'    VkDeviceSize growthRatio = .*?pool\.nextChunkSize \*= 2u;\n', code, re.S)
        source = tree / 'rule.cpp'
        source.write_text(HARNESS.replace('@RULE@', rule.group(0)).replace('@GROWTH@', growth.group(0)))
        cls.program = tree / 'rule'
        subprocess.run(['c++', '-std=c++17', '-o', str(cls.program), str(source)], check=True)

    def sizes(self, size, allocated, next_chunk, unified=True, mapped=False):
        out = subprocess.run([str(self.program), str(int(unified)), str(int(mapped)), str(int(next_chunk * MIB)),
                              str(int(allocated * MIB)), str(int(size * MIB))],
                             check=True, capture_output=True, text=True).stdout
        return [int(value) / MIB for value in out.split()]

    def chunk(self, *args, **kwargs):
        """MiB of the new chunk for a resource of `size` MiB; 0 when the resource gets its own allocation."""
        return self.sizes(*args, **kwargs)[0]

    def following(self, *args, **kwargs):
        """MiB of the chunk after the new one."""
        return self.sizes(*args, **kwargs)[1]

    def test_one_large_image_does_not_make_a_large_chunk(self):
        self.assertEqual(self.chunk(45, allocated=60, next_chunk=16), 0)

    def test_a_small_resource_still_shares_a_chunk(self):
        self.assertEqual(self.chunk(1, allocated=60, next_chunk=16), 16)

    def test_a_large_game_does_not_make_many_own_allocations(self):
        self.assertEqual(self.chunk(45, allocated=2048, next_chunk=256), 256)

    def test_a_mapped_resource_never_gets_its_own_allocation_here(self):
        self.assertEqual(self.chunk(45, allocated=60, next_chunk=16, mapped=True), 64)

    def test_devices_with_their_own_graphics_memory_keep_the_upstream_rule(self):
        self.assertEqual(self.chunk(45, allocated=60, next_chunk=16, unified=False), 256)

    def test_chunks_grow_at_an_eighth_of_the_allocated_memory(self):
        self.assertEqual(self.following(1, allocated=60, next_chunk=16), 16)
        self.assertEqual(self.following(1, allocated=128, next_chunk=16), 32)

    def test_with_their_own_graphics_memory_chunks_grow_at_half_of_it(self):
        self.assertEqual(self.following(1, allocated=60, next_chunk=16, unified=False), 32)


if __name__ == '__main__':
    unittest.main()
