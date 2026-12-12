import unittest

from validate_recipe import validate_recipe


def sample(**overrides):
    return dict(version=2, model=1, tokenIds=[3, 10946] + [0] * 10, seed=4294967295,
                format=1, motion=1, hotX=0, hotY=17) | overrides


class ValidateRecipeTest(unittest.TestCase):
    def test_valid_gif_and_png(self):
        self.assertEqual(validate_recipe(sample()).token_ids, (3, 10946))
        self.assertEqual(validate_recipe(sample(format=0, motion=0)).format, 0)

    def test_unknown_fields_and_noninteger_types_are_rejected(self):
        for raw in (sample(url="unused"), sample(seed=True), sample(version=2.0),
                    sample(model="1"), sample(data=b"unused"), sample(hotX=18),
                    sample(seed=-1), sample(format=0), sample(motion=2)):
            with self.subTest(keys=tuple(raw)):
                with self.assertRaises(ValueError):
                    validate_recipe(raw)

    def test_missing_field_and_invalid_padding_are_rejected(self):
        missing = sample()
        del missing["model"]
        for raw in (missing, sample(tokenIds=[0] * 12), sample(tokenIds=[3, 0, 4] + [0] * 9),
                    sample(tokenIds=[2] + [0] * 11), sample(tokenIds=[3, 0.0] + [0] * 10)):
            with self.assertRaises(ValueError):
                validate_recipe(raw)
