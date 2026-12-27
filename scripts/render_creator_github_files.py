"""Pure, no-write renderer for a fully verified current creator file bundle."""
from html import escape
import re
from unicodedata import category

from firebase_gallery_catalog import Unavailable, timestamp
from stage_github_gallery import ASSETS, CAPTIONS
from stage_firebase_gallery import approved_public_catalog_title
from reviewed_regular_metadata import reviewed_regular_metadata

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


def _approved_caption(kind, caption):
    return type(caption) is str and (caption in CAPTION or approved_public_catalog_title(kind, caption))


def _rows(rows, confirmed_assets, *, allow_undated=False):
    if type(rows) is not list or type(confirmed_assets) is not frozenset:
        raise Unavailable()
    found = set()
    for row in rows:
        if (type(row) is not dict or row.keys() != ROW_KEYS
                or row["kind"] not in ("expert", "vector")
                or not _approved_caption(row["kind"], row["caption"])):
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
    if not _approved_caption(row["kind"], caption):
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
LIBRARY_CREATOR_PLACEHOLDER = "Sample cursor"
LIBRARY_UNLISTED_STEMS = frozenset({
    "cursor-ce98afabef95e5a864d82e043b95a9ad9c91e3246dbaa80f5035eb9a91d5344d",
    "cursor-29cc4072fbdccbc17404c20d8a539023b5e98138f1b9d8969d53c90775ab2a42",
    "cursor-3f6702271f285fe05ed855fdd670ca1fa192376ac5a808bad6eaffb0bd2e972f",
})


# Preserve display titles for exact artwork already reviewed in the public library.
LIBRARY_DISPLAY_TITLES = {
    "cursor-bdc0921191fe6a5feadb94d191f0f3072dbd9026b06df6767dea1377bc3f4760": "Fire",
    "cursor-b4a7dbad0d66aeae641d28edf07fdfca6c3d1f7236a81053380816213b47b089": "Neon Alien",
    "cursor-0caa3942eee0232a1203e34585125269fb70a16f49ee68d2cad5f9fe2400916b": "Unicorn",
    "cursor-6865927be3fddb4d66e299dafaaf57e81a351b715f7238fe9cb5ee47beb0018c": "Ember",
    "cursor-981043f2d1c20330554a805335e5371fb00f7debe67fcf26a4ca9b0ceaa07e15": "Golden Arrow",
    "cursor-db92854851448cc1bad0fd02b078aecd0973de1ad55365b890732088fa92dcae": "Aqua Spark",
}


def _library_title(row, public_assets=None, recovered=None):
    reviewed = (recovered or {}).get(row["stem"]) or reviewed_regular_metadata(row, public_assets)
    return reviewed[0] if reviewed is not None else LIBRARY_DISPLAY_TITLES.get(row["stem"], row["caption"])


def _library_creator(row, public_assets=None, *, prefix="", recovered=None):
    reviewed = (recovered or {}).get(row["stem"]) or reviewed_regular_metadata(row, public_assets)
    if reviewed is None:
        return LIBRARY_CREATOR_PLACEHOLDER
    return f"[`{reviewed[1]}`]({prefix}creators/{reviewed[1]}/)"


def _library_card_tables(rows, public_assets=None, *, recovered=None):
    tables = []
    for offset in range(0, len(rows), 3):
        cards = rows[offset:offset + 3]

        def table_row(cell):
            cells = [cell(row) for row in cards] + [" "] * (3 - len(cards))
            return "| " + " | ".join(cells) + " |"

        names = table_row(lambda r: f"**[{_library_title(r, public_assets, recovered)}](cursors/{r['stem']}.md)**")
        images = table_row(lambda r: f'<a href="cursors/{r["stem"]}.md">'
                           + _library_image(r["stem"], _library_title(r, public_assets, recovered), 47, square=True) + "</a>")
        downloads = table_row(lambda r: f"[Download]({LIBRARY_RELEASE}{r['stem']}.pointify)")
        tables.append("\n".join([names, "| :---: | :---: | :---: |", images, table_row(lambda r: _library_creator(r, public_assets, recovered=recovered)), downloads]))
    return tables


def verified_expert_creator_link(proof):
    return f'<a href="{PAGE_BASE}{_alias(proof["alias"])}">{_name(proof["name"]).replace(chr(124), "&#124;")}</a>'


def render_library_detail(row, name, public_assets, recovered, *, verified_expert=None):
    stem, caption = row["stem"], _library_title(row, public_assets, recovered)
    if verified_expert is not None and (row["kind"] != "expert" or name != "Expert" or verified_expert["stem"] != stem):
        raise Unavailable()
    creator = (_library_creator(row, public_assets, prefix="../", recovered=recovered) if verified_expert is None
               else verified_expert_creator_link(verified_expert))
    return "\n\n".join((
        f"# {caption}", f"Type: {name}", creator,
        f'<a href="{LIBRARY_RELEASE}{stem}.png">{_library_image(stem, caption, 260)}</a>',
        (f"[**Download image**]({LIBRARY_RELEASE}{stem}.png) · "
         f"[**Download cursor profile**]({LIBRARY_RELEASE}{stem}.pointify)"),
        "[Back to the cursor library](../README.md)",
    )) + "\n"



def render_public_cursor_library(*, regular, expert, public_assets, previous_stems, recovered_metadata=None):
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
    recovered = {} if recovered_metadata is None else recovered_metadata
    if recovered:
        # Only the already-moderated exact reviewed legacy tuples can override
        # historical display suppression. No caller-supplied arbitrary stems.
        from plan_exact_legacy_candidate import CREATOR, MISSING_STEM, MISSING_PNG, MISSING_PROFILE, _PALETTE, _SHAPE_LABELS
        from plan_exact_regular_adoption import OLD_STEM, OLD_PNG, OLD_PROFILE
        allowed = {OLD_STEM:(OLD_PNG,OLD_PROFILE),MISSING_STEM:(MISSING_PNG,MISSING_PROFILE)}
        regular_stems = {row["stem"] for group in lists[0] for row in group}
        if type(recovered) is not dict or not set(recovered) <= allowed.keys() & regular_stems:
            raise Unavailable()
        labels = {color+" "+shape for color,_ in _PALETTE for shape in _SHAPE_LABELS.values()}
        for stem,metadata in recovered.items():
            if (type(metadata) is not tuple or len(metadata)!=2 or metadata[1]!=CREATOR
                    or type(metadata[0]) is not str or metadata[0] not in labels
                    or tuple(public_assets.get(stem+suffix) for suffix in (".png",".pointify"))!=allowed[stem]):
                raise Unavailable()
    elif type(recovered) is not dict:
        raise Unavailable()
    files = {}
    body = ["# Pointify Community Cursor Library",
            "Browse public Regular and Expert cursors.",
            "[Back to Pointify](../../README.md)"]

    def append_cursor(row, name):
        stem = row["stem"]
        files[f"{LIBRARY_DIR}/cursors/{stem}.md"] = render_library_detail(row, name, public_assets, recovered)

    for (_, name), (dated, undated) in zip(LIBRARY_SECTIONS, lists):
        body += [f"## {name}"]
        visible_dated = [row for row in dated if row["stem"] not in LIBRARY_UNLISTED_STEMS or row["stem"] in recovered]
        visible_undated = [row for row in undated if row["stem"] not in LIBRARY_UNLISTED_STEMS or row["stem"] in recovered]
        if not (visible_dated or visible_undated):
            body += ["No cursors listed in this category yet."]
        body.extend(_library_card_tables(visible_dated, public_assets, recovered=recovered))
        body.extend(_library_card_tables(visible_undated, public_assets, recovered=recovered))
        for row in dated + undated:
            append_cursor(row, name)
    files[f"{LIBRARY_DIR}/README.md"] = "\n\n".join(body) + "\n"
    retired = tuple(sorted(previous_stems - stems))
    return files, tuple(f"{LIBRARY_DIR}/cursors/{stem}.md" for stem in retired), retired
