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


DEMO_SPEC = importlib.util.spec_from_file_location("localization_demo", Path(__file__).with_name("localization-demo.py"))
demo = importlib.util.module_from_spec(DEMO_SPEC)
DEMO_SPEC.loader.exec_module(demo)


class LocalizationDemoTest(unittest.TestCase):
    def test_tracked_examples_have_expected_content_and_matching_source_formats(self):
        for locale, localized_apply in (("he", "החלת הסמן"), ("es", "Aplicar puntero")):
            with self.subTest(locale=locale):
                xml, errors = demo.validate(demo.ROOT, locale)
                self.assertEqual([], errors)
                self.assertIn(localized_apply, xml)
                self.assertIn("%1$d", xml)
                self.assertIn("%2$s", xml)
                self.assertIn("%3$.2f", xml)
                self.assertIn("%4$s", xml)
                self.assertIn('quantity="one"', xml)
                self.assertIn('quantity="other"', xml)

    def test_bidi_rejects_missing_hebrew_and_embedded_overrides(self):
        self.assertEqual([], demo.bidi_errors('<resources><string name="x">שמירה %1$d</string></resources>', "he"))
        self.assertEqual(1, len(demo.bidi_errors('<resources><string name="x">Save</string></resources>', "he")))
        bad = '<resources><string name="x">עברית \u202e%1$d</string></resources>'
        self.assertEqual(1, len(demo.bidi_errors(bad, "he")))

    def test_cli_check_does_not_emit_xml_and_export_is_copy_ready(self):
        from contextlib import redirect_stdout
        from io import StringIO

        out = StringIO()
        with redirect_stdout(out):
            self.assertEqual(0, demo.main(["he", "--check"], root=demo.ROOT))
            self.assertEqual("", out.getvalue())
            self.assertEqual(0, demo.main(["es"], root=demo.ROOT))
        expected = (demo.demo_directory(demo.ROOT, "es") / "strings.xml").read_text(encoding="utf-8")
        self.assertEqual(expected, out.getvalue())


if __name__ == "__main__":
    unittest.main()
