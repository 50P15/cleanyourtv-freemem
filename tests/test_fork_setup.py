"""This fork's "Set up this TV" (Setup.java) applies the same guards as the scripts it stands in for."""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[1]
SETUP = ROOT / "launcher/app/src/main/java/com/gathin/tvhome/Setup.java"


def java_pattern(text, name):
    m = re.search(r'static final Pattern %s = Pattern\.compile\("((?:[^"\\]|\\.)*)"\);' % name, text)
    assert m, "%s not found in Setup.java" % name
    return m.group(1).encode().decode("unicode_escape")


def shell_value(path, name):
    m = re.search(r"^%s='([^']+)'$" % name, path.read_text(encoding="utf-8"), re.M)
    assert m, "%s not found in %s" % (name, path)
    return m.group(1)


class ForkSetupGuardsTest(unittest.TestCase):
    def setUp(self):
        self.java = SETUP.read_text(encoding="utf-8")

    def test_core_patterns_match_disable_sh(self):
        disable = ROOT / "tools/disable.sh"
        self.assertEqual(shell_value(disable, "CORE_RE"), java_pattern(self.java, "CORE_RE"))
        self.assertEqual(shell_value(disable, "CORE_OK"), java_pattern(self.java, "CORE_OK"))

    def test_stock_launchers_match_build_and_install(self):
        script = (ROOT / "launcher/build-and-install.sh").read_text(encoding="utf-8")
        known = re.search(r'^KNOWN_STOCK_LAUNCHERS="([^"]+)"$', script, re.M).group(1).split()
        block = re.search(r"STOCK_LAUNCHERS = Arrays\.asList\(([^;]+)\);", self.java).group(1)
        self.assertEqual(known, re.findall(r'"([^"]+)"', block))


if __name__ == "__main__":
    unittest.main()
