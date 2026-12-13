"""Check fixed 18x18 pixels, hotspot, GIF round-trip and truly held-out base seeds."""
from base64 import b64decode
from collections import defaultdict
from ctypes import CDLL, POINTER, c_char_p, c_int, c_size_t, c_uint8
from hashlib import sha256
from io import BytesIO
import json
from pathlib import Path
import sys

from PIL import Image, ImageDraw

EDGE = 18
RGBA_LEN = EDGE * EDGE * 4
FRAMES = 6
FAMILIES = frozenset(("fire", "flame"))
DELAYS_MS = [110, 80, 100, 120, 80, 100]


class Kernel:
    def __init__(self, library):
        lib = CDLL(str(library.resolve()))
        self.subject = lib.pointify_fire_v1_subject
        self.subject.argtypes = [c_char_p, c_size_t]
        self.subject.restype = c_int
        self.fire = lib.pointify_fire_v1
        self.fire.argtypes = [POINTER(c_uint8), c_size_t, c_int, c_int, c_int,
                             POINTER(c_uint8), c_size_t]
        self.fire.restype = c_int
        elapsed = (c_int * FRAMES)()
        delays = lib.pointify_fire_v1_delays
        delays.argtypes = [POINTER(c_int), c_size_t]
        assert delays(elapsed, FRAMES) == FRAMES
        assert [x * 10 for x in elapsed] == DELAYS_MS

    def choose_subject(self, label):
        value = label.encode("ascii")
        return self.subject(value, len(value))

    def timeline(self, source, eligible, x=9, y=9):
        result = (c_uint8 * (RGBA_LEN * FRAMES))(*([23] * (RGBA_LEN * FRAMES)))
        count = self.fire((c_uint8 * RGBA_LEN).from_buffer_copy(source), len(source),
                          int(eligible), x, y, result, len(result))
        if count == 0:
            assert set(result) == {23}
            return None
        assert count == FRAMES
        return tuple(bytes(result[i:i + RGBA_LEN]) for i in range(0, len(result), RGBA_LEN))


def gif(frames):
    fs = [Image.frombytes("RGBA", (EDGE, EDGE), x) for x in frames]
    keys = sorted({c[:3] for img in fs for c in img.getdata() if c[3]})
    assert len(keys) <= 255
    palette = [0, 0, 0] + [v for c in keys for v in c]
    palette.extend([0] * (768 - len(palette)))
    ids = {c: i+1 for i,c in enumerate(keys)}
    indexed = []
    for img in fs:
        data = Image.new("P", (EDGE, EDGE))
        data.putpalette(palette)
        data.putdata([ids[c[:3]] if c[3] else 0 for c in img.getdata()])
        indexed.append(data)
    output = BytesIO()
    indexed[0].save(output, format="GIF", append_images=indexed[1:], save_all=True,
                    optimize=False, transparency=0, disposal=2, duration=DELAYS_MS, loop=0)
    decoded = Image.open(BytesIO(output.getvalue()))
    assert decoded.n_frames == FRAMES
    for i, img in enumerate(fs):
        decoded.seek(i)
        assert decoded.info["duration"] == DELAYS_MS[i]
        decoded_rgba = decoded.convert("RGBA")
        assert all(p == q if q[3] else not p[3]
                   for p,q in zip(decoded_rgba.getdata(), img.getdata()))
    return output.getvalue(), fs


def main(manifest, libs, out):
    out.mkdir(exist_ok=True)
    points = json.loads(manifest.read_text())
    kernels = [Kernel(x) for x in libs]
    contact = Image.new("RGB", (660, 76 * len(points)), (23, 28, 40))
    draw = ImageDraw.Draw(contact)
    counter = defaultdict(lambda: [0,0])
    reports = []
    for kernel in kernels:
        assert kernel.choose_subject("fire") == 1
        assert kernel.choose_subject("flame") == 2
        for wrong in ("Fire", "fire ", "campfire", "flame\x00", "blue fire", "red fire", "dragon"):
            assert kernel.choose_subject(wrong) == 0
    for row, (family,seed,digest,encoded) in enumerate(points):
        png = b64decode(encoded, validate=True)
        assert sha256(png).hexdigest() == digest
        still = Image.open(BytesIO(png))
        assert still.size == (EDGE, EDGE) and still.mode == "RGBA"
        rgba = still.tobytes()
        subject = kernels[0].choose_subject(family)
        assert bool(subject) == (family in FAMILIES)
        native = kernels[0].timeline(rgba, subject)
        for other in kernels[1:]:
            assert other.timeline(rgba, other.choose_subject(family)) == native
        counter[family][0] += 1
        counter[family][1] += bool(native)
        assert kernels[0].timeline(rgba, False) is None
        assert kernels[0].timeline(rgba, True, 0, 9) is None
        unsupported_shape = (family in ("pencil", "ring", "dragon")
                             and kernels[0].timeline(rgba, True) is None)
        label = f"{family}-{seed}"
        draw.text((4, 76*row+15), f"{label} {'motion' if native else 'declined'}", fill="white")
        report = {"sample":label, "source_sha256":digest, "accepted":bool(native),
                  "control_declined_when_mislabeled": unsupported_shape}
        frames = [still]
        if native is not None:
            assert native[0] == rgba and len(set(native)) >= 3
            hotspot = 4*(9*EDGE+9)
            fixed_base = 4*EDGE*11
            assert all(x[hotspot:hotspot+4] == rgba[hotspot:hotspot+4] for x in native)
            assert all(x[fixed_base:] == rgba[fixed_base:] for x in native)
            report["changed_pixels"] = [sum(a[i:i+4] != rgba[i:i+4] for i in range(0,RGBA_LEN,4))
                                        for a in native]
            data, frames = gif(native)
            report["timeline_sha256"] = sha256(b"".join(native)).hexdigest()
            report["gif_sha256"] = sha256(data).hexdigest()
            (out/(label+".gif")).write_bytes(data)
        reports.append(report)
        for i,img in enumerate(frames):
            zoom = img.resize((54,54), Image.Resampling.NEAREST)
            contact.paste(zoom,(175+i*73,76*row+4),zoom)
    (out/"motions.json").write_text(json.dumps(reports, indent=2)+"\n")
    contact.save(out/"contact.png")
    print(dict(counter))
    print("Mislabeled non-fire geometric denials:",
          sum(r["control_declined_when_mislabeled"] for r in reports))


if __name__ == "__main__":
    main(Path(sys.argv[1]), [Path(p) for p in sys.argv[3:]], Path(sys.argv[2]))
