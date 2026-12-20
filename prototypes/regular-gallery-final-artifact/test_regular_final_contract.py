"""Offline synthetic contract tests only. No provider or deployed Rules dependencies."""
from dataclasses import replace
from hashlib import sha256
from io import BytesIO
import json
import unittest

from PIL import Image

from firebase_gallery_vector import Unavailable, vector_profile
from regular_final_contract import (
    RegularFinalSnapshot, SCHEMA, Versioned, select_saved_regular_png,
)

SOURCE_VERSION = "2026-12-20T00:00:00.121Z"
FINAL_VERSION = "2026-12-20T00:00:00.122Z"
OP = "1" * 64
KEY = "2" * 64
INCARNATION = "3" * 64


def fixture():
    vector = {
        "version": 1, "status": "published", "hasImage": False,
        "pointer": {"shape": "Arrow", "fill": -1, "outline": -16777216,
                    "size": 24, "stroke": 1, "opacity": .9, "x": .25, "y": .3},
    }
    source = vector_profile(vector, owner_visible=True)
    canonical = json.dumps(json.loads(source), sort_keys=True, separators=(",", ":"), allow_nan=False)
    image = Image.new("RGBA", (100, 100))
    image.paste("white", (15, 12, 20, 26))
    stream = BytesIO()
    image.save(stream, format="PNG")
    png = stream.getvalue()
    shared = {"schema": SCHEMA, "operationId": OP, "publicationKey": KEY, "incarnation": INCARNATION}
    digests = {"pngSha256": sha256(png).hexdigest(), "pixelSha256": sha256(image.tobytes()).hexdigest()}
    ready = shared | digests | {"state": "ready", "action": "publish", "authGeneration": 5,
                                "sourceVersion": SOURCE_VERSION,
                                "vectorSha256": sha256(canonical.encode("utf-8")).hexdigest()}
    return RegularFinalSnapshot(
        current_source=Versioned(vector, SOURCE_VERSION),
        current_publication_key=KEY,
        current_incarnation=INCARNATION,
        current_auth_generation=5,
        current_owner_visible=True,
        current_erasure_clear=True,
        final=Versioned(ready, FINAL_VERSION),
        current_pointer=Versioned(shared, FINAL_VERSION),
        sidecar=Versioned(shared | digests | {"mime": "image/png", "png": png}, FINAL_VERSION),
    )


def select(snapshot, op=OP):
    return select_saved_regular_png(snapshot, expected_operation=op, enabled=True)


class RegularFinalContractTests(unittest.TestCase):
    def test_returns_exact_original_normalized_png_without_new_render(self):
        s = fixture()
        self.assertIs(select(s), s.sidecar.fields["png"])

    def test_default_off_and_raw_app_receipt_are_rejected(self):
        s = fixture()
        with self.assertRaises(Unavailable):
            select_saved_regular_png(s, expected_operation=OP)
        app_receipt = {"schema": 1, "operationId": OP, "action": "publish", "designId": "fixture_1"}
        with self.assertRaises(Unavailable):
            select(replace(s, final=replace(s.final, fields=app_receipt)))

    def test_visibility_erasure_source_version_and_same_bytes_new_generation_fail_closed(self):
        s = fixture()
        hidden = s.current_source.fields | {"status": "hidden"}
        for changes in (
            {"current_owner_visible": False}, {"current_erasure_clear": False},
            {"current_auth_generation": 6}, {"current_incarnation": "4" * 64},
            {"current_source": replace(s.current_source, fields=hidden)},
            {"current_source": replace(s.current_source, version="2026-12-20T00:00:00.123Z")},
        ):
            with self.subTest(changes=changes), self.assertRaises(Unavailable):
                select(replace(s, **changes))

    def test_pointer_and_operation_require_same_final_commit(self):
        s = fixture()
        with self.assertRaises(Unavailable):
            select(replace(s, current_pointer=replace(s.current_pointer, version=SOURCE_VERSION)))
        with self.assertRaises(Unavailable):
            select(s, "4" * 64)

    def test_vector_recipe_and_both_media_digests_are_bound(self):
        s = fixture()
        changed = s.current_source.fields | {"pointer": s.current_source.fields["pointer"] | {"stroke": 3}}
        with self.assertRaises(Unavailable):
            select(replace(s, current_source=replace(s.current_source, fields=changed)))
        for field in ("pngSha256", "pixelSha256"):
            with self.subTest(field=field), self.assertRaises(Unavailable):
                select(replace(s,
                    final=replace(s.final, fields=s.final.fields | {field: "0" * 64}),
                    sidecar=replace(s.sidecar, fields=s.sidecar.fields | {field: "0" * 64}),
                ))


if __name__ == "__main__":
    unittest.main()
