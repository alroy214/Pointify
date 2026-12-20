"""Scoped offline contract tests; the PNG adapter is a fixture, not a Render backend."""
from dataclasses import replace
from hashlib import sha256
import io
import unittest

from PIL import Image

from firebase_gallery_regular_png import Unavailable, materialize, plan_create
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


if __name__ == "__main__":
    unittest.main()
