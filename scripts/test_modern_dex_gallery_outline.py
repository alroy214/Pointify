"""Pixel regression for the exact deployed CairoSVG and native outline geometry."""
import hashlib
import json
from importlib.metadata import version
from io import BytesIO
import unittest

from cairosvg import svg2png
from PIL import Image

from firebase_gallery_vector import SHAPES, vector_svg


def as_svg(shape, size, stroke, *, opacity=1, fill=-65536, outline=-15790321):
    return vector_svg(json.dumps({
        "shape": shape, "size": size, "stroke": stroke, "opacity": opacity,
        "fill": fill, "outline": outline, "x": .18, "y": .10,
    }).encode())


class RegularModernDexPixels(unittest.TestCase):
    def test_centered_native_width_for_the_two_observed_profiles(self):
        self.assertEqual(version("CairoSVG"), "2.8.2")
        # At y=45, the original native 24-unit shape edge is approximately
        # x=3.895; normalized to 100 it remains centered around x=16.23.
        edge = 3.895 * 100 / 24
        for size, stroke in [(30.0122, 2.12056), (36, 2)]:
            with self.subTest(size=size, stroke=stroke):
                raw = svg2png(bytestring=as_svg("ModernDex", size, stroke),
                              output_width=100, output_height=100, unsafe=False)
                im = Image.open(BytesIO(raw)).convert("RGBA")
                self.assertEqual(im.size, (100, 100))
                # At row 45 the measured outline comprises the gray pixels
                # before the solid fill, with one pixel of antialias tolerance.
                line = [im.getpixel((x, 45)) for x in range(30)]
                outline = [x for x, (r, g, b, a) in enumerate(line)
                           if a >= 128 and r < 100 and g < 80 and b < 80]
                self.assertTrue(outline)
                half = 50 * stroke / size
                self.assertLessEqual(abs(min(outline) + .5 - (edge - half)), 1)
                self.assertLessEqual(abs(max(outline) + .5 - (edge + half)), 1)
                self.assertEqual(line[9][3], 0)  # pre-fix outline incorrectly covers it
                self.assertEqual(line[25], (255, 0, 0, 255))

    def test_other_shapes_are_byte_identical_to_the_deployed_svg(self):
        blobs = [as_svg(shape, 34, 2.4, opacity=.85, fill=-14537936, outline=-7944021)
                 for shape in sorted(SHAPES - {"ModernDex"})]
        self.assertEqual(len(blobs), 10)
        self.assertEqual(hashlib.sha256(b"\n".join(blobs)).hexdigest(),
                         "962a431dbbf25ee390a8a035a7d486e55922de6d77ca16c1fa2ed1eb9a0eee0e")


if __name__ == "__main__":
    unittest.main()
