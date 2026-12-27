"""Proof-only Expert one-row detail bytes from exact existing library writer.

Source: scripts/render_creator_github_files.py at
 a08f3eee35571e62808aa369c6329a6d9571cdca
(_library_title, _library_creator, _library_image, append_cursor).
This isolated backend does not contain the writer renderer. Do not fabricate
complete inventory just to call its full-catalog renderer; the detail template
below is confined to one exact Expert row. No files, attribution changes or
public writes. A moderated detail that differs is deliberately not approved.
"""
import re

from expert_public_share_projection import LIBRARY_RELEASE, _hex, _require
from firebase_gallery_catalog import timestamp

STEM = re.compile(r"cursor-[a-f0-9]{64}")
# Exact writer-reviewed display titles; not guessed from source artwork/digest.
DISPLAY_TITLES = {
    "cursor-bdc0921191fe6a5feadb94d191f0f3072dbd9026b06df6767dea1377bc3f4760": "Fire",
    "cursor-b4a7dbad0d66aeae641d28edf07fdfca6c3d1f7236a81053380816213b47b089": "Neon Alien",
    "cursor-0caa3942eee0232a1203e34585125269fb70a16f49ee68d2cad5f9fe2400916b": "Unicorn",
    "cursor-6865927be3fddb4d66e299dafaaf57e81a351b715f7238fe9cb5ee47beb0018c": "Ember",
    "cursor-981043f2d1c20330554a805335e5371fb00f7debe67fcf26a4ca9b0ceaa07e15": "Golden Arrow",
    "cursor-db92854851448cc1bad0fd02b078aecd0973de1ad55365b890732088fa92dcae": "Aqua Spark",
}


def render_exact_expert_detail(row, public_assets):
    """Exact unsupplemented Expert writer body, for byte comparison only.

    The existing writer's placeholder is retained only to match its actual
    unmoderated output. This does not assert that a real creator is a sample.
    Any moderated page needs its separately verified exact renderer inputs;
    never use creator text obtained from the observed page as expected bytes.
    """
    _require(type(row) is dict and set(row) == {"kind", "stem", "caption", "publishedAt"}
             and row["kind"] == "expert" and type(row["stem"]) is str
             and STEM.fullmatch(row["stem"]) is not None and row["caption"] == "Expert")
    if row["publishedAt"] is not None:
        timestamp(row["publishedAt"])
    stem = row["stem"]
    _require(type(public_assets) is dict and set(public_assets) == {stem + ".png", stem + ".pointify"}
             and all(_hex(value) for value in public_assets.values()))
    caption = DISPLAY_TITLES.get(stem, row["caption"])
    image = f'<img src="{LIBRARY_RELEASE}{stem}.png" alt="{caption} cursor" width="260">'
    body = "\n\n".join((
        f"# {caption}", "Type: Expert", "Sample cursor",
        f'<a href="{LIBRARY_RELEASE}{stem}.png">{image}</a>',
        (f"[**Download image**]({LIBRARY_RELEASE}{stem}.png) · "
         f"[**Download cursor profile**]({LIBRARY_RELEASE}{stem}.pointify)"),
        "[Back to the cursor library](../README.md)",
    )) + "\n"
    return body.encode("utf-8")
