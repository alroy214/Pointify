from base64 import b64decode
from hashlib import sha256
import io
import json
import unittest

from PIL import Image
from firebase_gallery_artifacts import MAX_BYTES, Unavailable, profile_artifact


class ArtifactsTest(unittest.TestCase):
    def setUp(self):
        image = Image.new("RGBA", (2, 2))
        image.putpixel((1, 1), (255, 0, 0, 255))
        fixture = io.BytesIO()
        image.save(fixture, format="PNG")
        payload = fixture.getvalue()
        self.row = {"payload": payload, "sha256": sha256(payload).hexdigest(), "mime": "image/png",
                    "status": "published", "hotspotX": .25, "hotspotY": .75}

    def test_expert_preserves_png_and_hotspot_without_renderer(self):
        result = json.loads(profile_artifact("expert", self.row, owner_visible=True))
        self.assertEqual((result["x"], result["y"]), (.25, .75))
        self.assertEqual(b64decode(result["image"]), self.row["payload"])

    def test_expert_rejects_hidden_unavailable_digest_format_and_size(self):
        for override in ({"status": "hidden"}, {"sha256": "a" * 64}, {"mime": "image/gif"},
                         {"payload": b"x" * (MAX_BYTES + 1)},
                         {"payload": b"not a PNG", "sha256": sha256(b"not a PNG").hexdigest()}):
            with self.assertRaises(Unavailable):
                profile_artifact("expert", self.row | override, owner_visible=True)
        with self.assertRaises(Unavailable):
            profile_artifact("expert", self.row, owner_visible=False)

    def test_vector_uses_only_valid_portable_recipe(self):
        pointer = {"shape": "Arrow", "fill": -1, "outline": -2, "size": 28,
                   "stroke": 1.5, "opacity": 1, "x": .25, "y": .75}
        row = {"status": "published", "version": 1, "hasImage": False, "pointer": pointer}
        self.assertIsNone(json.loads(profile_artifact("vector", row, owner_visible=True))["image"])
        with self.assertRaises(Unavailable):
            profile_artifact("vector", row | {"hasImage": True}, owner_visible=True)
