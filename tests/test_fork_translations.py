"""This fork's strings (values/strings_fork.xml) and their translations, values-*/strings_fork.xml.

A translation may leave strings out (they show in English), but every string it has must be one the
English file has, with the same format specifiers, and a folder that carries the fork's file must also
be a language the launcher ships (it has a strings.xml). Android refuses a name defined twice in one
folder, so a fork string must not also be in that folder's strings.xml.
"""
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

RES = Path(__file__).resolve().parents[1] / "launcher/app/src/main/res"
SPEC = re.compile(r"%(?:\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[a-zA-Z]")


def strings(path):
    return {e.attrib["name"]: "".join(e.itertext()) for e in ET.parse(path).getroot() if e.tag == "string"}


class ForkTranslationsTest(unittest.TestCase):
    def test_every_translation_matches_the_english_file(self):
        english = strings(RES / "values/strings_fork.xml")
        self.assertGreaterEqual(len(english), 50)
        folders = sorted(RES.glob("values-*/strings_fork.xml"))
        self.assertGreaterEqual(len(folders), 6)
        for path in folders:
            folder = path.parent.name
            with self.subTest(folder=folder):
                self.assertTrue((path.parent / "strings.xml").is_file(), f"{folder} is not a shipped language")
                translated = strings(path)
                self.assertEqual(sorted(set(translated) - set(english)), [],
                                 f"{folder}/strings_fork.xml names strings values/strings_fork.xml does not have")
                for name, text in translated.items():
                    self.assertEqual(sorted(SPEC.findall(english[name])), sorted(SPEC.findall(text)),
                                     f"{folder}: `{name}` changes the %-specifiers")
                self.assertEqual(sorted(set(translated) & set(strings(path.parent / "strings.xml"))), [],
                                 f"{folder}: a fork string is also in strings.xml")

    def test_the_english_fork_strings_are_not_also_in_strings_xml(self):
        both = set(strings(RES / "values/strings_fork.xml")) & set(strings(RES / "values/strings.xml"))
        self.assertEqual(sorted(both), [])


if __name__ == "__main__":
    unittest.main()
