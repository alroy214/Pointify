"""Read-only Firebase Preview to GitHub gallery files. Never publishes files."""
from base64 import b64decode
from datetime import datetime, timezone
from hashlib import sha256
from io import BytesIO
from xml.etree import ElementTree
import argparse
import json
import os
import re
from pathlib import Path

from firebase_gallery_catalog import Unavailable
from firebase_gallery_projection import plan
from firebase_gallery_sources import PREFIX, package_selected_profile, read_verified_sources
from firebase_gallery_vector import vector_svg
from firestore_server import FirestoreError
from stage_firebase_gallery import BEGIN, END, FEATURED, stage

PROJECT = "pointify-community-preview"
ASSETS = "https://github.com/alroy214/Pointify/releases/download/community-gallery/"
# Curated captions for exact reviewed demo artwork, never user-supplied Markdown.
CAPTIONS = {
    ("expert", "cb994b5d502c8f22fda6811898a2e2509ffefd9ed217ccbae39d21d749bed221"): "Fire",
    ("expert", "f0250309c571b19bd663a568132988a7e74496fdab42f9b1bc797d12bc13f75e"): "Unicorn",
    ("expert", "3925bc4c869c7ee88caa727c2c9e23798b51b2440e68e43d2094da94867bb41a"): "Neon Alien",
    ("vector", "b3db326451d8adc7cf00724742b5157188b4b199e62d877089d12b94007a3758"): "Neon",
}


def cursor_caption(kind, profile):
    if kind == "expert":
        content = b64decode(json.loads(profile)["image"], validate=True)
    else:
        content = profile
    return CAPTIONS.get((kind, sha256(content).hexdigest()), "Expert" if kind == "expert" else "Vector")


def preview_png(kind, profile):
    from PIL import Image
    if kind == "vector":
        from cairosvg import svg2png
        svg = vector_svg(profile)
        # CairoSVG does not honor the browser's non-scaling stroke on ModernDex.
        # Its path uses a 24px grid scaled to 100px, so compensate before rasterizing.
        if json.loads(profile)["shape"] == "ModernDex":
            root = ElementTree.fromstring(svg)
            path = root.find("{http://www.w3.org/2000/svg}path")
            if path is None or path.attrib.get("vector-effect") != "non-scaling-stroke":
                raise Unavailable()
            del path.attrib["vector-effect"]
            path.set("stroke-width", f'{float(path.attrib["stroke-width"]) * 24 / 100:.8g}')
            svg = ElementTree.tostring(root)
        return svg2png(bytestring=svg, output_width=100, output_height=100)
    source = b64decode(json.loads(profile)["image"], validate=True)
    with Image.open(BytesIO(source), formats=("PNG",)) as opened:
        if not 1 <= opened.width <= 256 or not 1 <= opened.height <= 256:
            raise Unavailable()
        if (opened.width, opened.height) == (100, 100):
            return source
        scale = 100 / max(opened.size)
        pixels = opened.convert("RGBA").resize(
            (max(1, round(opened.width * scale)), max(1, round(opened.height * scale))),
            Image.Resampling.NEAREST,
        )
        canvas = Image.new("RGBA", (100, 100))
        canvas.alpha_composite(pixels, ((100 - pixels.width) // 2, (100 - pixels.height) // 2))
        output = BytesIO()
        canvas.save(output, format="PNG")
        return output.getvalue()


def build(db, readme, *, cutoff):
    """Package only the newest eligible three, in one read-only snapshot."""
    if db.prefix != PREFIX:
        raise Unavailable()
    stage(readme, [])  # Validate one managed block and the fixed featured inventory.

    def read(tx):
        community, gallery = db.read(tx, ("config", "community"), ("config", "communityGallery"),
                                     mask=["enabled", "publicReadEnabled"])
        if (community is None or gallery is None
                or community.fields.get("enabled") is not True
                or community.fields.get("publicReadEnabled") is not True
                or gallery.fields.get("enabled") is not True):
            raise Unavailable()
        vectors, experts, complete_vector, complete_expert = read_verified_sources(db, tx)
        index, meta, bindings = plan(vectors, experts, cutoff=cutoff,
                                     vector_complete=complete_vector, expert_complete=complete_expert)
        files, lines = {}, ["", "### Latest from the Community", ""]
        selected = index["ids"][:3]
        headings, images, links = [], [], []
        for identifier in selected:
            kind = meta[identifier]["kind"]
            profile = package_selected_profile(db, tx, bindings[identifier])
            preview = preview_png(kind, profile)
            stem = "cursor-" + sha256(identifier.encode("ascii") + sha256(profile).digest() + sha256(preview).digest()).hexdigest()
            file_name, preview_name = stem + ".pointify", stem + ".png"
            files[file_name], files[preview_name] = profile, preview
            label = cursor_caption(kind, profile)
            headings.append(f"**{label}**")
            images.append(f'<img src="{ASSETS}{preview_name}" alt="{label} cursor" width="78">')
            links.append(f"[Download]({ASSETS}{file_name})")
        if selected:
            lines.extend("| " + " | ".join(row) + " |" for row in (headings, [":---:"] * len(headings), images, links))
        else:
            lines.append("No public Community cursors are available right now.")
        prefix, remainder = readme.split(BEGIN, 1)
        _, suffix = remainder.split(END, 1)
        files["README.md"] = (prefix + BEGIN + "\n".join(lines) + "\n" + END + suffix).encode("utf-8")
        return files, []

    return db.transact(read, read_only=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    if (os.environ.get("GOOGLE_CLOUD_PROJECT") != PROJECT
            or os.environ.get("FIRESTORE_EMULATOR_HOST")
            or os.environ.get("FIREBASE_AUTH_EMULATOR_HOST")):
        raise SystemExit("Exact Firebase Preview context required.")
    try:
        token = os.environ.get("FIREBASE_PREVIEW_READ_ACCESS_TOKEN", "")
        if not re.fullmatch(r"[A-Za-z0-9._~-]{20,4096}", token):
            raise Unavailable()
        from firestore_server import Firestore
        db = Firestore(PROJECT, oauth_token=lambda: token)
        cutoff = datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")
        files = build(db, Path("README.md").read_text(encoding="utf-8"), cutoff=cutoff)
        # Runner-local directory is exclusively created; no artifacts are uploaded by this job.
        args.output.mkdir(mode=0o700)
        for name, payload in files.items():
            with (args.output / name).open("xb") as stream:
                stream.write(payload)
    except FirestoreError as error:
        codes = {"PERMISSION_DENIED", "UNAUTHENTICATED", "FAILED_PRECONDITION", "RESOURCE_EXHAUSTED", "UNAVAILABLE", "DEADLINE_EXCEEDED"}
        code = error.code if error.code in codes else "OTHER"
        raise SystemExit(f"Firestore read failed ({code}); no publish attempted.") from None
    except Exception:
        raise SystemExit("GitHub gallery staging failed; no Firebase or GitHub write attempted.") from None
    print(f"Prepared {(len(files) - 1) // 2} cursors in the runner's temporary directory.")


if __name__ == "__main__":
    main()
