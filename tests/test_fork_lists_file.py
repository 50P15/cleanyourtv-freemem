"""lists/debloat-lists.tsv, what "Set up this TV" downloads from GitHub ("Look for newer lists"), against examples/.

The launcher's build writes it (generateDebloatLists in launcher/app/build.gradle); after examples/ changes, a
build refreshes it and the file goes in the same commit. This checks that each list and its packages match.
"""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[1]
NAME = re.compile(r"[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+")
FILE = re.compile(r"debloat.*\.txt")


def expected():
    out = {}
    for d in sorted((p for p in (ROOT / "examples").iterdir() if p.is_dir()), key=lambda p: p.name):
        for f in sorted((p for p in d.iterdir() if p.is_file() and FILE.fullmatch(p.name)), key=lambda p: p.name):
            pkgs = []
            for line in re.split(r"\r\n|\r|\n", f.read_text(encoding="utf-8").replace("\ufeff", "")):
                words = re.sub(r"#.*$", "", line).strip().split()
                if words and NAME.fullmatch(words[0]) and words[0] not in pkgs:
                    pkgs.append(words[0])
            if pkgs:
                out[f"{d.name}/{f.name}"] = pkgs
    return out


class ForkListsFileTest(unittest.TestCase):
    def test_the_published_lists_match_examples(self):
        got = {}
        for line in (ROOT / "lists/debloat-lists.tsv").read_text(encoding="utf-8").rstrip("\n").split("\n"):
            fields = line.split("\t")
            self.assertEqual(len(fields), 5, line[:80])
            got[fields[0]] = fields[3].split(" ")
        want = expected()
        self.assertEqual(sorted(set(want) - set(got)), [], "lists missing: build the launcher to refresh the file")
        self.assertEqual(sorted(set(got) - set(want)), [], "lists gone from examples/: build the launcher")
        for key in want:
            self.assertEqual(got[key], want[key], f"{key} changed: build the launcher to refresh the file")


if __name__ == "__main__":
    unittest.main()
