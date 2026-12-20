"""Scoped offline contract tests; the PNG adapter is a fixture, not a Render backend."""
from dataclasses import replace
from hashlib import sha256
from types import SimpleNamespace
import io
import unittest
from unittest.mock import patch

from PIL import Image

from firebase_gallery_regular_png import Unavailable, materialize, materialize_cairo, plan_create
from firebase_gallery_vector import vector_profile, vector_svg

REVISION = "1" * 64
RECORD = {
    "version": 1, "status": "published", "hasImage": False,
    "pointer": {"shape": "Arrow", "fill": -1, "outline": -16777216,
                "size": 24, "stroke": 1, "opacity": .9, "x": .25, "y": .3},
}


def fixture_png(colour="white"):
    image = Image.new("RGBA", (100, 100))
    image.paste(colour, (16, 12, 26, 26))
    buf = io.BytesIO()
    image.save(buf, format="PNG")
    return buf.getvalue()


class RegularGalleryPNGTests(unittest.TestCase):
    def render(self, png, *, record=RECORD, revision=REVISION, visible=True, enabled=True):
        seen = []
        result = materialize(
            record, trusted_revision=revision, owner_visible=visible,
            render_png=lambda svg: seen.append(svg) or png, enabled=enabled,
        )
        self.assertEqual(seen, [vector_svg(vector_profile(record, owner_visible=True))])
        return result

    def plan(self, result, *, record=RECORD, revision=REVISION, visible=True, existing=None, enabled=True):
        return plan_create(
            result, current_record=record, trusted_revision=revision,
            owner_visible=visible, existing=existing, enabled=enabled,
        )

    def test_exact_bytes_and_digest_from_allowlisted_svg(self):
        png = fixture_png()
        result = self.render(png)
        self.assertIs(result.png, png)
        self.assertEqual(result.sha256, sha256(png).hexdigest())
        self.assertEqual(result.source.revision, REVISION)
        self.assertIs(self.plan(result), result)

    def test_retry_is_idempotent_but_conflicting_bytes_do_not_replace_storage(self):
        result = self.render(fixture_png())
        self.assertIsNone(self.plan(result, existing=self.render(fixture_png())))
        with self.assertRaises(Unavailable):
            self.plan(result, existing=self.render(fixture_png("blue")))
        with self.assertRaises(Unavailable):
            self.plan(replace(result, sha256="0" * 64))

    def test_recheck_blocks_hidden_owner_revision_and_changed_recipe(self):
        result = self.render(fixture_png())
        for change in (
            {"record": RECORD | {"status": "hidden"}},
            {"visible": False},
            {"revision": "2" * 64},
            {"record": RECORD | {"pointer": RECORD["pointer"] | {"stroke": 3}}},
        ):
            with self.subTest(change=change), self.assertRaises(Unavailable):
                self.plan(result, **change)

    def test_default_off_no_timestamp_fallback_and_never_renders_untrusted_input(self):
        for change in (
            {},
            {"enabled": True, "trusted_revision": None},
            {"enabled": True, "trusted_revision": "2026-12-20T00:00:00Z"},
            {"enabled": True, "record": RECORD | {"hasImage": True}},
            {"enabled": True, "record": RECORD | {"pointer": RECORD["pointer"] | {"shape": "<svg>"}}},
        ):
            args = {"record": RECORD | {"updatedAt": REVISION}, "trusted_revision": REVISION,
                    "owner_visible": True, "render_png": lambda _: self.fail("unexpected rasterization")}
            with self.subTest(change=change), self.assertRaises(Unavailable):
                materialize(**(args | change))
        with self.assertRaises(Unavailable):
            self.plan(self.render(fixture_png()), enabled=False)

    def test_invalid_png_cannot_be_planned(self):
        with self.assertRaises(Unavailable):
            self.render(b"not a png")
        result = self.render(fixture_png())
        with self.assertRaises(Unavailable):
            self.plan(replace(result, png=b"not a png"))


class CairoRegularGalleryPNGTests(unittest.TestCase):
    def materialize(self, record=RECORD, *, enabled=True):
        return materialize_cairo(record, trusted_revision=REVISION, owner_visible=True, enabled=enabled)

    def test_missing_backend_or_unapproved_version_is_unavailable(self):
        for error in (ModuleNotFoundError("cairosvg"), OSError("native cairo missing")):
            with patch("firebase_gallery_regular_png.import_module", side_effect=error):
                with self.assertRaisesRegex(Unavailable, "Cairo renderer unavailable"):
                    self.materialize()
        wrong = SimpleNamespace(__version__="unapproved", svg2png=lambda **_: self.fail("wrong version"))
        with patch("firebase_gallery_regular_png.import_module", return_value=wrong):
            with self.assertRaisesRegex(Unavailable, "Cairo renderer unavailable"):
                self.materialize()

    def test_default_off_and_unsafe_recipe_do_not_import_backend(self):
        with patch("firebase_gallery_regular_png.import_module") as backend:
            with self.assertRaises(Unavailable):
                self.materialize(enabled=False)
            with self.assertRaises(Unavailable):
                self.materialize(RECORD | {"pointer": RECORD["pointer"] | {"shape": "<svg>"}})
            backend.assert_not_called()

    def test_real_arrow_pixels_and_exact_gallery_png_bytes(self):
        from cairosvg import svg2png

        result = self.materialize()
        source = vector_svg(vector_profile(RECORD, owner_visible=True))
        expected = svg2png(bytestring=source, output_width=100, output_height=100, unsafe=False)
        self.assertEqual(result.png, self.materialize().png)
        self.assertEqual(result.sha256, sha256(result.png).hexdigest())
        self.assertNotEqual(result.png, expected)
        with Image.open(io.BytesIO(expected)) as native:
            original_pixels = native.convert("RGBA").tobytes()
        with Image.open(io.BytesIO(result.png)) as image:
            pixels = image.convert("RGBA")
            self.assertEqual((image.format, image.size), ("PNG", (100, 100)))
            self.assertEqual(pixels.tobytes(), original_pixels)
            self.assertEqual(pixels.getpixel((0, 0)), (0, 0, 0, 0))
            self.assertEqual(pixels.getpixel((22, 34)), (255, 255, 255, 230))


if __name__ == "__main__":
    unittest.main()
