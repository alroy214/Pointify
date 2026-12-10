"""Regression tests for the localization gate; standard library only."""
import importlib.util
import tempfile
import unittest
from pathlib import Path

SPEC = importlib.util.spec_from_file_location("localization", Path(__file__).with_name("check-localization.py"))
localization = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(localization)


class LocalizationTest(unittest.TestCase):
    def resources(self, xml):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory)
            (path / "strings.xml").write_text("<resources>" + xml + "</resources>", encoding="utf-8")
            return localization.load(path)

    def test_reordered_arguments_and_escaped_percent(self):
        source = self.resources('<string name="label">%1$s %2$d%%</string>')
        translated = self.resources('<string name="label">%2$d%% %1$s</string>')
        self.assertEqual([], localization.compare(source, translated))

    def test_missing_extra_and_wrong_type(self):
        source = self.resources('<string name="a">%1$d</string><string name="b">B</string>')
        translated = self.resources('<string name="a">%1$s</string><string name="c">C</string>')
        errors = localization.compare(source, translated)
        self.assertEqual(3, len(errors))

    def test_non_translatable_excluded(self):
        source = self.resources('<string name="id" translatable="false">Pointify</string>')
        self.assertEqual([], localization.compare(source, {}))

    def test_plural_categories_can_differ(self):
        source = self.resources('<plurals name="count"><item quantity="one">%1$d</item><item quantity="other">%1$d</item></plurals>')
        translated = self.resources('<plurals name="count"><item quantity="two">%1$d</item><item quantity="other">%1$d</item></plurals>')
        self.assertEqual([], localization.compare(source, translated))

    def test_invalid_plural_and_duplicate_resource(self):
        for xml in ('<plurals name="count"><item quantity="one">one</item></plurals>',
                    '<string name="a">A</string><string name="a">B</string>'):
            with self.subTest(xml=xml), self.assertRaises(ValueError):
                self.resources(xml)

    def test_unindexed_argument_rejected(self):
        with self.assertRaises(ValueError):
            self.resources('<string name="a">%s</string>')

    def test_string_array_length(self):
        source = self.resources('<string-array name="labels"><item>A</item><item>B</item></string-array>')
        translated = self.resources('<string-array name="labels"><item>A</item></string-array>')
        self.assertTrue(localization.compare(source, translated))


if __name__ == "__main__":
    unittest.main()
