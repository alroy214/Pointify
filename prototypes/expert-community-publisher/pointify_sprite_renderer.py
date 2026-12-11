"""Preview-only canonical rendering from pinned Pointify assets; no client bytes."""
import ctypes as c
from hashlib import sha256
from io import BytesIO
import json
import random
from pathlib import Path

from PIL import Image

from expert_media_ingest import require
from expert_recipe import Recipe, RecipeSpec
from expert_staging import Rendered

MODEL_SHA = "9463bbafc304d173488a736bfc1dac7c407883d8b792a5968fdb40637428e747"
VOCAB_SHA = "a4568a00cc140e9b321f26a31bbed91dd15e9a664fa3f65b90e269d228456178"
PALETTE_SHA = "c847f2c7a43df1354a77813c5dc68a2cefbcac211b0ac4159d7d91480a990650"
PROMPTS = {1: "red dragon", 2: "yellow pointed pencil", 3: "hollow green ring", 4: "black white penguin"}
SPEC = RecipeSpec(1, MODEL_SHA, frozenset(
    (kind, subject, 0, 0, kind) for kind in (0, 1) for subject in PROMPTS
))
EDGE = 16
PADDED = EDGE + 2
CELL = EDGE * EDGE
CHANNELS = CELL * 4
ANCHOR = PADDED // 2
HOTSPOT = (ANCHOR + 0.5) / PADDED
SCALES = (100, 94, 86, 82, 86, 94)
F = c.c_float


def read_pinned(path: Path, size: int, digest: str) -> bytes:
    with path.open("rb") as stream:
        data = stream.read(size + 1)
    require(len(data) == size and sha256(data).hexdigest() == digest, "renderer asset pin mismatch")
    return data


def f32(value):
    return F(value).value


def timestep(index):
    return 0.0 if index == 16 else f32(1 - f32(f32(f32(1 - f32(0.05)) * index) / 15))


def nearest(z, pixel, colors):
    target = tuple(z[pixel + channel * CELL] for channel in range(3))
    def distance(rgb):
        red, green, blue = (f32(x - y) for x, y in zip(target, rgb))
        return f32(f32(f32(red * red) + f32(green * green)) + f32(blue * blue))
    return min(range(len(colors)), key=lambda index: distance(colors[index])) + 1


def pulse_frame(indexed, scale):
    def source_at(position):
        delta = position - ANCHOR
        distance = (abs(delta) * 100 + scale // 2) // scale
        return ANCHOR + (distance if delta >= 0 else -distance)
    frame = indexed.copy()
    for y in range(PADDED):
        for x in range(PADDED):
            sx, sy = source_at(x), source_at(y)
            frame.putpixel((x, y), indexed.getpixel((sx, sy)) if 0 <= sx < PADDED and 0 <= sy < PADDED else 0)
    return frame


class PointifySpriteRenderer:
    """Deterministic for an approved recipe. Deploy with trusted native binary and assets only."""
    def __init__(self, asset_root: Path, native: Path):
        model = read_pinned(asset_root / "model.onnx", 17_670_779, MODEL_SHA)
        self.model = c.create_string_buffer(model)
        vocabulary = json.loads(read_pinned(asset_root / "vocab.json", 192_974, VOCAB_SHA))
        self.tokens = {key: [vocabulary[word] for word in value.split()] for key, value in PROMPTS.items()}
        self.palette = read_pinned(asset_root / "palette.bin", 12_291, PALETTE_SHA)
        self.colors = [tuple(f32(f32(v / 127.5) - 1) for v in self.palette[i:i+3])
                       for i in range(3, len(self.palette), 3)]
        library = c.CDLL(str(native.resolve(strict=True)))
        self.predict = library.pointify_mp1_predict
        self.predict.restype = c.c_int
        self.predict.argtypes = (c.c_void_p, c.c_size_t, c.POINTER(F), F, c.POINTER(c.c_int32), c.POINTER(F))

    def render(self, recipe: Recipe, *, expected_model_sha256: str) -> Rendered:
        require(expected_model_sha256 == MODEL_SHA, "unsupported model")
        require(recipe.version == SPEC.version and
                (recipe.format, recipe.subject, recipe.style, recipe.palette, recipe.motion) in SPEC.allowed and
                type(recipe.seed) is int and 0 <= recipe.seed < 2**32, "unsupported renderer recipe")
        tokens = self.tokens[recipe.subject]
        random_source = random.Random(recipe.seed)
        noise = [random_source.gauss(0.0, 1.0) for _ in range(CHANNELS)]
        rgba, indexed = self.render_token_grid(tokens, noise)
        binary = BytesIO()
        if recipe.format == 0:
            rgba.save(binary, format="PNG")
        else:
            frames = [pulse_frame(indexed, scale) for scale in SCALES]
            require(any(frame.tobytes() != frames[0].tobytes() for frame in frames), "sprite cannot animate")
            frames[0].save(binary, format="GIF", save_all=True, append_images=frames[1:],
                           loop=0, duration=150, disposal=2, optimize=False, transparency=0)
        return Rendered(binary.getvalue(), HOTSPOT, HOTSPOT)

    def render_token_grid(self, tokens, noise):
        require(1 <= len(tokens) <= 12 and all(
            type(token) is int and 3 <= token <= 10946 for token in tokens
        ), "invalid model token IDs")
        require(len(noise) == CHANNELS, "invalid seed-expanded noise")
        ids = (c.c_int32 * 24)(*(list(tokens) + [0] * (12 - len(tokens)) + [2] + [0] * 11))
        z = (F * CHANNELS)(*noise)
        output = (F * (CHANNELS * 2))()
        for i in range(16):
            t = timestep(i)
            require(self.predict(self.model, 17_670_779, z, t, ids, output) == 0, "sprite generation failed")
            ratio = f32(timestep(i + 1) / t)
            for n in range(CHANNELS):
                base = output[n + CHANNELS]
                estimate = f32(base + f32(1.5 * f32(output[n] - base)))
                z[n] = f32(f32(ratio * z[n]) + f32(f32(1 - ratio) * estimate))
        rgba = Image.new("RGBA", (PADDED, PADDED))
        indexed = Image.new("P", (PADDED, PADDED))
        gif_palette = [0, 0, 0]
        for index in range(1, 256):
            color = 255 if index == 255 else index - 1
            gif_palette.extend(((color >> 5) * 255 // 7, (color >> 2 & 7) * 255 // 7, (color & 3) * 255 // 3))
        indexed.putpalette(gif_palette)
        for n in range(CELL):
            if z[n + 3 * CELL] >= 0.0:
                index = nearest(z, n, self.colors)
                r, g, b = self.palette[index * 3:index * 3 + 3]
                xy = (1 + n % EDGE, 1 + n // EDGE)
                rgba.putpixel(xy, (r, g, b, 255))
                indexed.putpixel(xy, min((((r >> 5) << 5) | ((g >> 5) << 2) | (b >> 6)) + 1, 255))
        require(rgba.getbbox() is not None, "empty sprite")
        return rgba, indexed
