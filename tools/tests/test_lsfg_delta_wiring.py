"""LSFG's delta passes continue their own motion from level to level; only the detail pass reads gamma's."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

if __package__:
    from .test_vk_terminal_callers import vulkan_include
else:
    from test_vk_terminal_callers import vulkan_include

LSFG = Path(__file__).resolve().parents[2] / 'app/src/main/cpp/framegen/lsfg'
SOURCES = ('common', 'mipmaps', 'alpha', 'beta', 'gamma', 'delta', 'generate', 'chain')


class LsfgDeltaWiringTest(unittest.TestCase):
    def test_each_level_reads_the_level_before(self):
        headers = vulkan_include()
        cxx = shutil.which(os.environ.get('CXX', 'c++'))
        if headers is None or not cxx:
            self.skipTest('A host C++ compiler and Vulkan headers (NDK or system) are required')
        with tempfile.TemporaryDirectory(prefix='droiddeck-lsfg-delta-') as tmp:
            (Path(tmp) / 'android').mkdir()
            (Path(tmp) / 'android/log.h').write_text(
                '#pragma once\nenum { ANDROID_LOG_INFO, ANDROID_LOG_WARN, ANDROID_LOG_ERROR };\n'
                'inline int __android_log_print(int, const char*, const char*, ...) { return 0; }\n')
            binary = Path(tmp) / 'wiring'
            built = subprocess.run(
                [cxx, '-std=c++20', '-UNDEBUG', '-I', tmp, '-I', str(LSFG), '-idirafter', str(headers),
                 *(str(LSFG / f'lsfg_{name}.cpp') for name in SOURCES),
                 str(Path(__file__).with_name('lsfg_delta_wiring_harness.cpp')), '-o', str(binary)],
                capture_output=True, text=True)
            self.assertEqual(built.returncode, 0, built.stdout + built.stderr)
            ran = subprocess.run([str(binary)], capture_output=True, text=True, timeout=30)
            self.assertEqual(ran.returncode, 0, ran.stdout + ran.stderr)


if __name__ == '__main__':
    unittest.main()
