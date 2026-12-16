"""Canonical V2 media from a validated recipe and the checked native Pointify model."""
from io import BytesIO
from struct import pack

from expert_staging import Rendered
from pointify_sprite_renderer import PADDED, SCALES
from recipe_noise import sample
from validate_recipe import validate_recipe


def _pulse(indices, scale, hot_x, hot_y):
    def project(position, origin):
        delta = position - origin
        magnitude = (abs(delta) * 100 + scale // 2) // scale
        return origin + (-magnitude if delta < 0 else magnitude)

    out = bytearray(PADDED * PADDED)
    for y in range(PADDED):
        sy = project(y, hot_y)
        for x in range(PADDED):
            sx = project(x, hot_x)
            if 0 <= sx < PADDED and 0 <= sy < PADDED:
                out[y * PADDED + x] = indices[sy * PADDED + sx]
    return bytes(out)


def _codes(indices):
    result = bytearray()
    counter = 0
    buffer = 0

    def emit(code):
        nonlocal counter, buffer
        buffer |= code << counter
        counter += 9
        while counter >= 8:
            result.append(buffer & 255)
            buffer >>= 8
            counter -= 8

    for index, value in enumerate(indices):
        if index % 240 == 0:
            emit(256)
        emit(value)
    emit(257)
    if counter:
        result.append(buffer)
    return result


def encode_cursor_gif(indexed, hot_x, hot_y):
    """Mirror Android's fixed six-frame encoder, including repeated frame timing."""
    size = pack("<HH", PADDED, PADDED)
    palette = indexed.getpalette()
    if len(palette) != 768:
        raise ValueError("expected the canonical 256-color palette")
    pixels = indexed.tobytes()
    frames = [_pulse(pixels, scale, hot_x, hot_y) for scale in SCALES]
    if all(frame == frames[0] for frame in frames):
        raise ValueError("sprite cannot animate")
    out = bytearray(b"GIF89a" + size + b"\xf7\x00\x00" + bytes(palette))
    out.extend(b"\x21\xff\x0bNETSCAPE2.0\x03\x01\x00\x00\x00")
    frame_header = b"\x21\xf9\x04\x09\x0f\x00\x00\x00\x2c" + bytes(4) + size + bytes((0, 8))
    for frame in frames:
        out.extend(frame_header)
        literals = _codes(frame)
        for offset in range(0, len(literals), 255):
            block = literals[offset:offset + 255]
            out.append(len(block))
            out.extend(block)
        out.append(0)
    out.append(0x3b)
    return bytes(out)


def render_recipe_v2(engine, raw_recipe):
    recipe = validate_recipe(raw_recipe)
    rgba, indexed = engine.render_token_grid(recipe.token_ids, sample(recipe.seed))
    if recipe.format == 0:
        binary = BytesIO()
        rgba.save(binary, format="PNG")
        payload = binary.getvalue()
    else:
        payload = encode_cursor_gif(indexed, recipe.hot_x, recipe.hot_y)
    return Rendered(payload, (recipe.hot_x + .5) / PADDED, (recipe.hot_y + .5) / PADDED)
