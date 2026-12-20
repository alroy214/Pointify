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


def _rows(rows, confirmed_assets, *, allow_undated=False):
    if type(rows) is not list or type(confirmed_assets) is not frozenset:
        raise Unavailable()
    found = set()
    for row in rows:
        if (type(row) is not dict or row.keys() != ROW_KEYS
                or row["kind"] not in ("expert", "vector") or row["caption"] not in CAPTION):
            raise Unavailable()
        stem = _stem(row["stem"])
        if not (allow_undated and row["publishedAt"] is None):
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



# The all-public library owns a separate path and release namespace. The
# existing newest-three pruner and forward-enrolled creator folders own neither.
LIBRARY_DIR = "docs/community-cursor-library"
LIBRARY_RELEASE = "https://github.com/alroy214/Pointify/releases/download/community-cursor-library/"
LIBRARY_DIGEST = re.compile(r"[a-f0-9]{64}")
LIBRARY_SECTIONS = (("vector", "Regular"), ("expert", "Expert"))


def _library_source(source, *, kind, public_assets, stems):
    # Only the trusted scanner may construct this snapshot. An event, client,
    # caller-provided JSON or set of release files cannot attest completeness.
    if (type(source) is not dict or source.keys() != {"revision", "complete", "rows"}
            or source["complete"] is not True or type(source["revision"]) is not str
            or not source["revision"] or type(source["rows"]) is not list):
        raise Unavailable()
    rendered = []
    for entry in source["rows"]:
        if (type(entry) is not dict or entry.keys() != {"row", "pngDigest", "profileDigest"}
                or type(entry["row"]) is not dict or entry["row"].get("kind") != kind):
            raise Unavailable()
        row = entry["row"]
        stem = _stem(row.get("stem"))
        if stem in stems:
            raise Unavailable()
        if type(row.get("caption")) is not str:
            raise Unavailable()
        try:
            _rows([row], frozenset({stem}), allow_undated=True)
        except ValueError:
            raise Unavailable() from None
        for suffix, digest in (("png", entry["pngDigest"]), ("pointify", entry["profileDigest"])):
            if (type(digest) is not str or not LIBRARY_DIGEST.fullmatch(digest)
                    or public_assets.get(f"{stem}.{suffix}") != digest):
                raise Unavailable()
        stems.add(stem)
        rendered.append(row)
    # Canonical newest-first within each labelled cursor type; stable tie break.
    rendered.sort(key=lambda row: row["stem"])
    dated = sorted((row for row in rendered if row["publishedAt"] is not None),
                   key=lambda row: timestamp(row["publishedAt"]), reverse=True)
    undated = [row for row in rendered if row["publishedAt"] is None]
    return dated, undated


def _library_image(stem, caption, width, *, square=False):
    height = f' height="{width}"' if square else ""
    return f'<img src="{LIBRARY_RELEASE}{stem}.png" alt="{caption} cursor" width="{width}"{height}>'


# Public browse presentation only. Keep normal inventory and existing direct
# pages intact; this is not a visibility or ownership change in Firebase.
LIBRARY_CREATOR_PLACEHOLDER = "Creator: Sample cursor"
LIBRARY_UNLISTED_STEMS = frozenset({
    "cursor-ce98afabef95e5a864d82e043b95a9ad9c91e3246dbaa80f5035eb9a91d5344d",
    "cursor-29cc4072fbdccbc17404c20d8a539023b5e98138f1b9d8969d53c90775ab2a42",
    "cursor-3f6702271f285fe05ed855fdd670ca1fa192376ac5a808bad6eaffb0bd2e972f",
})


def _library_card_tables(rows, *, cursor_prefix="cursors/", creator_label=None):
    tables = []
    for offset in range(0, len(rows), 3):
        cards = rows[offset:offset + 3]

        def table_row(cell):
            cells = [cell(row) for row in cards] + [" "] * (3 - len(cards))
            return "| " + " | ".join(cells) + " |"

        names = table_row(lambda r: f"**[{r['caption']}]({cursor_prefix}{r['stem']}.md)**")
        images = table_row(lambda r: f'<a href="{cursor_prefix}{r["stem"]}.md">'
                           + _library_image(r["stem"], r["caption"], 47, square=True) + "</a>")
        downloads = table_row(lambda r: f"[Download]({LIBRARY_RELEASE}{r['stem']}.pointify)")
        tables.append("\n".join([names, "| :---: | :---: | :---: |", images, table_row(creator_label or (lambda _: LIBRARY_CREATOR_PLACEHOLDER)), downloads]))
    return tables


def render_public_cursor_library(*, regular, expert, public_assets, previous_stems):
    """Pure plan from a complete, same-snapshot trusted public inventory.

    public_assets contains independently confirmed exact release digests.
    previous_stems must come from the previous normal moderated library
    publication. Returns (text files, stale paths, retired stems); nothing is
    written or deleted here, and none of the evidence enters public files.
    """
    if type(public_assets) is not dict or type(previous_stems) is not frozenset:
        raise Unavailable()
    for stem in previous_stems:
        _stem(stem)
    stems = set()
    lists = (_library_source(regular, kind="vector", public_assets=public_assets, stems=stems),
             _library_source(expert, kind="expert", public_assets=public_assets, stems=stems))
    if regular["revision"] != expert["revision"]:
        raise Unavailable()
    files = {}
    body = ["# Pointify Community Cursor Library",
            "Browse public Regular and Expert cursors.",
            "[Back to Pointify](../../README.md)"]

    def append_cursor(row, name):
        stem, caption = row["stem"], row["caption"]
        href = f"cursors/{stem}.md"
        files[f"{LIBRARY_DIR}/{href}"] = "\n\n".join((
            f"# {caption}", f"Type: {name}", LIBRARY_CREATOR_PLACEHOLDER,
            f'<a href="{LIBRARY_RELEASE}{stem}.png">{_library_image(stem, caption, 260)}</a>',
            (f"[**Download image**]({LIBRARY_RELEASE}{stem}.png) · "
             f"[**Download cursor profile**]({LIBRARY_RELEASE}{stem}.pointify)"),
            "[Back to the cursor library](../README.md)",
        )) + "\n"

    for (_, name), (dated, undated) in zip(LIBRARY_SECTIONS, lists):
        body += [f"## {name}"]
        visible_dated = [row for row in dated if row["stem"] not in LIBRARY_UNLISTED_STEMS]
        visible_undated = [row for row in undated if row["stem"] not in LIBRARY_UNLISTED_STEMS]
        if not (visible_dated or visible_undated):
            body += ["No cursors listed in this category yet."]
        body.extend(_library_card_tables(visible_dated))
        body.extend(_library_card_tables(visible_undated))
        for row in dated + undated:
            append_cursor(row, name)
    files[f"{LIBRARY_DIR}/README.md"] = "\n\n".join(body) + "\n"
    retired = tuple(sorted(previous_stems - stems))
    return files, tuple(f"{LIBRARY_DIR}/cursors/{stem}.md" for stem in retired), retired


LIBRARY_CREATOR_HANDLE = re.compile(r"[a-z0-9_]{3,40}")


def render_verified_library_creator_views(*, regular, expert, public_assets, creators, revision):
    """Stage same-layout creator views from an independently verified public join.

    A trusted source attests the full current publicly linked inventory for
    each alias, and that its handle is public. This renderer does not perform
    that join and cannot publish or authorize any profile. The existing writer
    does not consume these review-only files.
    """
    if (type(creators) is not tuple or type(revision) is not str or not revision
            or type(public_assets) is not dict):
        raise Unavailable()
    stems = set()
    lists = (_library_source(regular, kind="vector", public_assets=public_assets, stems=stems),
             _library_source(expert, kind="expert", public_assets=public_assets, stems=stems))
    if regular["revision"] != revision or expert["revision"] != revision:
        raise Unavailable()
    by_stem, aliases, handles, files = {}, set(), set(), {}
    for creator in creators:
        if (type(creator) is not dict or creator.keys() != {"alias", "publicHandle", "complete", "stems"}
                or creator["complete"] is not True or type(creator["stems"]) is not frozenset):
            raise Unavailable()
        alias, handle, owned = _alias(creator["alias"]), creator["publicHandle"], creator["stems"]
        if (type(handle) is not str or not LIBRARY_CREATOR_HANDLE.fullmatch(handle)
                or alias in aliases or handle in handles or not owned or not owned <= stems
                or any(stem in by_stem for stem in owned)):
            raise Unavailable()
        aliases.add(alias)
        handles.add(handle)
        for stem in owned:
            by_stem[stem] = alias, handle
        profile = [f"<h1>{handle}</h1>", "[Back to the full gallery](../../README.md)"]
        for (_, label), (dated, undated) in zip(LIBRARY_SECTIONS, lists):
            selected = [row for row in dated + undated if row["stem"] in owned]
            if selected:
                profile.append(f"## {label}")
                profile.extend(_library_card_tables(selected, cursor_prefix="../../cursors/",
                                                   creator_label=lambda _: f"Creator: {handle}"))
        files[f"{LIBRARY_DIR}/creators/{alias}/README.md"] = "\n\n".join(profile) + "\n"

    def link(row):
        identity = by_stem.get(row["stem"])
        if identity is None:
            return LIBRARY_CREATOR_PLACEHOLDER
        alias, handle = identity
        return f"Creator: [`{handle}`](creators/{alias}/)"

    gallery = ["# Pointify Community Cursor Library", "Browse public Regular and Expert cursors.",
               "[Back to Pointify](../../README.md)"]
    for (_, label), (dated, undated) in zip(LIBRARY_SECTIONS, lists):
        gallery.append(f"## {label}")
        visible_dated = [row for row in dated if row["stem"] not in LIBRARY_UNLISTED_STEMS]
        visible_undated = [row for row in undated if row["stem"] not in LIBRARY_UNLISTED_STEMS]
        if not (visible_dated or visible_undated):
            gallery.append("No cursors listed in this category yet.")
        gallery.extend(_library_card_tables(visible_dated, creator_label=link))
        gallery.extend(_library_card_tables(visible_undated, creator_label=link))
    files[f"{LIBRARY_DIR}/README.md"] = "\n\n".join(gallery) + "\n"
    return files
