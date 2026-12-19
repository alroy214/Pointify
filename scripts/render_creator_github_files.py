"""Pure, no-write renderer for a fully verified current creator file bundle."""
from html import escape
import re
from unicodedata import category

from firebase_gallery_catalog import Unavailable, timestamp
from stage_github_gallery import ASSETS, CAPTIONS

PAGE_BASE = "https://alroy214.github.io/Pointify/creator/?creator="
STEM = re.compile(r"cursor-[a-f0-9]{64}")
ALIAS = re.compile(r"[a-f0-9]{32}")
CAPTION = frozenset(CAPTIONS.values()) | {"Expert", "Vector"}
ROW_KEYS = {"kind", "stem", "publishedAt", "caption"}


def _stem(value):
    if type(value) is not str or not STEM.fullmatch(value):
        raise Unavailable()
    return value


def _alias(value):
    if type(value) is not str or not ALIAS.fullmatch(value):
        raise Unavailable()
    return value


def _name(value):
    if (type(value) is not str or not value.strip() or len(value) > 100
            or any(category(char) in {"Cc", "Cf", "Cs", "Zl", "Zp"} for char in value)):
        raise Unavailable()
    return escape(value, quote=True)


def _rows(rows, confirmed_assets):
    if type(rows) is not list or type(confirmed_assets) is not frozenset:
        raise Unavailable()
    found = set()
    for row in rows:
        if (type(row) is not dict or row.keys() != ROW_KEYS
                or row["kind"] not in ("expert", "vector") or row["caption"] not in CAPTION):
            raise Unavailable()
        stem = _stem(row["stem"])
        timestamp(row["publishedAt"])
        if stem not in confirmed_assets or stem in found:
            raise Unavailable()
        found.add(stem)
    return rows


def _image(stem, caption, width):
    return f'<img src="{ASSETS}{stem}.png" alt="{caption} cursor" width="{width}">'


def _downloads(stem):
    return (f"[**Download image**]({ASSETS}{stem}.png) · "
            f"[**Download cursor profile**]({ASSETS}{stem}.pointify)")


def render_cursor_page(row, *, verified_live_alias=None):
    stem = _stem(row["stem"])
    caption = row["caption"]
    if caption not in CAPTION:
        raise Unavailable()
    text = [f"# {caption}", _image(stem, caption, 260)]
    if verified_live_alias is not None:
        text.append(f"[**Creator Profile**]({PAGE_BASE}{_alias(verified_live_alias)})")
    text += [_downloads(stem), "[Back to the gallery](../../README.md#latest-from-the-community)"]
    return "\n\n".join(text) + "\n"


def render_creator_candidate(rows, *, alias, public_name, deployed_cutover, trusted_enrolled_at,
                             confirmed_assets, completeness_attested, verified_live_creator_for_stem):
    """Return review-only files; never upload Markdown or modify the repo.

    Enrollment time must come from the independently attested public event
    recorded by the trusted operator, not a guessed time or a client flag.
    Confirmed stems must already have both exact expected release assets.
    """
    if completeness_attested is not True:
        raise Unavailable()
    safe_alias = _alias(alias)
    if timestamp(trusted_enrolled_at) < timestamp(deployed_cutover):
        raise Unavailable()
    rows = _rows(rows, confirmed_assets)
    if not rows:
        return {}
    body = ["<h1>" + _name(public_name) + "</h1>", "## Public cursors"]
    output = {}
    for row in rows:
        stem, caption = row["stem"], row["caption"]
        body += [f"### {caption}",
                 f'<a href="../community-gallery-previews/{stem}.md">{_image(stem, caption, 260)}</a>',
                 _downloads(stem)]
        live_alias = verified_live_creator_for_stem.get(stem)
        if live_alias is not None and live_alias != safe_alias:
            raise Unavailable()
        output[f"docs/community-gallery-previews/{stem}.md"] = render_cursor_page(row, verified_live_alias=live_alias)
    body.append("[Back to the gallery](../../README.md#latest-from-the-community)")
    output[f"docs/community-creator-previews/{safe_alias}.md"] = "\n\n".join(body) + "\n"
    return output


def render_community_table(rows, *, confirmed_assets, verified_live_creator_for_stem):
    """Preserve column alignment; an unverified creator has no clickable label."""
    rows = _rows(rows, confirmed_assets)
    if not 1 <= len(rows) <= 3:
        raise Unavailable()
    titles, previews, profiles, downloads = [], [], [], []
    for row in rows:
        stem, caption = row["stem"], row["caption"]
        titles.append(f"**{caption}**")
        previews.append(f'<a href="docs/community-gallery-previews/{stem}.md">{_image(stem, caption, 78)}</a>')
        alias = verified_live_creator_for_stem.get(stem)
        profiles.append(f"[Creator Profile]({PAGE_BASE}{_alias(alias)})" if alias is not None else "")
        downloads.append(f"[Download]({ASSETS}{stem}.pointify)")
    lines = [titles, [":---:"] * len(rows), previews]
    if any(profiles):
        lines.append(profiles)
    lines.append(downloads)
    return "\n".join("| " + " | ".join(line) + " |" for line in lines) + "\n"
