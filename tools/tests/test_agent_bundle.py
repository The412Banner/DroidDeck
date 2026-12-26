import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


def bundled():
    names = {}
    for line in (ROOT / 'app/build.gradle').read_text().splitlines():
        if "into('agent/ctl')" not in line:
            continue
        source = ROOT / re.search(r"rootProject\.file\('([^']+)'\)", line).group(1)
        for item in re.findall(r"'([^']+)'", line.split('include', 1)[1].split(';')[0]) if 'include' in line else [None]:
            path = source / item if item else source
            names[path.name] = path
    return names


class AgentBundleTest(unittest.TestCase):
    def test_every_bundled_file_exists(self):
        files = bundled()
        self.assertIn('droiddeckctl', files)
        self.assertEqual([name for name, path in files.items() if not path.is_file()], [])

    def test_the_guides_link_only_to_bundled_guides(self):
        files = bundled()
        for name, path in files.items():
            if path.suffix == '.md':
                for link in re.findall(r"\]\((?!https?:)([^)#]+\.md)", path.read_text()):
                    self.assertIn(link, files, name)

    def test_the_tools_import_only_bundled_modules(self):
        files = bundled()
        local = {path.stem for path in (ROOT / 'tools').glob('*.py')}
        for name, path in files.items():
            if path.suffix == '.md':
                continue
            for module in re.findall(r"^\s*(?:import|from) (\w+)", path.read_text(), re.M):
                if module in local:
                    self.assertIn(f'{module}.py', files, name)


if __name__ == '__main__':
    unittest.main()
