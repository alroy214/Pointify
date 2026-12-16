from hashlib import sha256
from io import BytesIO
import json
import os
from pathlib import Path
import unittest

from PIL import Image, ImageSequence

from pointify_sprite_renderer import PointifySpriteRenderer
from render_recipe import encode_cursor_gif, render_recipe_v2


@unittest.skipUnless(os.getenv("POINTIFY_SPRITE_ASSETS"), "exact renderer assets required")
class CanonicalRecipeV2Test(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        assets = Path(os.environ["POINTIFY_SPRITE_ASSETS"])
        cls.renderer = PointifySpriteRenderer(assets, Path(os.environ["POINTIFY_SPRITE_NATIVE"]))
        cls.vocab = json.loads((assets / "vocab.json").read_text())

    def wire(self, kind):
        tokens = [self.vocab["red"], self.vocab["dragon"]] + [0] * 10
        return dict(version=2, model=1, tokenIds=tokens, seed=42, format=kind,
                    motion=kind, hotX=9, hotY=9)

    def test_exact_asset_png_is_deterministic_transparent_and_bounded(self):
        wire = self.wire(0)
        output = render_recipe_v2(self.renderer, wire)
        repeated = render_recipe_v2(self.renderer, wire)
        png = Image.open(BytesIO(output.payload)).convert("RGBA")
        self.assertEqual(sha256(output.payload).digest(), sha256(repeated.payload).digest())
        self.assertEqual(png.size, (18, 18))
        self.assertEqual(png.getpixel((0, 0)), (0, 0, 0, 0))
        self.assertIsNotNone(png.getbbox())
        self.assertEqual((output.hotspot_x, output.hotspot_y), (9.5 / 18, 9.5 / 18))

    def test_real_model_gif_has_all_six_frames_and_no_client_payload(self):
        raw = self.wire(1)
        gif = render_recipe_v2(self.renderer, raw)
        image = Image.open(BytesIO(gif.payload))
        self.assertEqual((image.n_frames, image.size, image.info["loop"]), (6, (18, 18), 0))
        for frame in ImageSequence.Iterator(image):
            self.assertEqual(frame.info["duration"], 150)
            self.assertEqual(frame.convert("RGBA").getpixel((0, 0))[3], 0)
        with self.assertRaises(ValueError):
            render_recipe_v2(self.renderer, raw | {"payload": "external-file"})

    @unittest.skipUnless(os.getenv("POINTIFY_KOTLIN_FIXTURE"), "Kotlin export fixture required")
    def test_gif_encoding_matches_android_bytes(self):
        folder = Path(os.environ["POINTIFY_KOTLIN_FIXTURE"])
        source = Image.open(folder / "dragon.png").convert("RGBA")
        expected = (folder / "dragon.gif").read_bytes()
        indexed = Image.new("P", source.size)
        with Image.open(BytesIO(expected)) as fixture:
            indexed.putpalette(fixture.getpalette())
        indexed.putdata([
            min(((r >> 5) << 5 | (g >> 5) << 2 | (b >> 6)) + 1, 255) if a else 0
            for r, g, b, a in source.getdata()
        ])
        self.assertEqual(encode_cursor_gif(indexed, 1, 6), expected)
