"""Anonymous exact Main and fixed release metadata adapter. Not mounted.

No GitHub App credential, writes, arbitrary ref, release, path, URL or selector.
The caller supplies a fresh instance of the existing PublicGithub anonymous
reader and the existing writer's independent one-row detail-rendering seam.
"""
from hashlib import sha1, sha256
import json
import re

from expert_public_share_projection import (
    ASSET_NAME, MAX_DETAIL_BYTES, ReleaseMetadataReadback,
    _bytes, _ledger_rows, _require, _source_stem, _verified_metadata_asset,
    verify_writer_receipt,
)
from firebase_gallery_catalog import Unavailable

MAIN = "main"
LIBRARY = "docs/community-cursor-library"
INDEX = LIBRARY + "/README.md"
LEDGER = LIBRARY + "/asset-index.json"
COMMIT = re.compile(r"[a-f0-9]{40}")
MAX_INDEX_BYTES = 100_000
MAX_LEDGER_BYTES = 100_000
SINGLE_RELEASE_PAGE = 100


def _pairs(rows):
    result = dict(rows)
    _require(len(result) == len(rows))
    return result


def _anonymous(github):
    # PublicGithub starts in this exact state. Never call its token/grant methods
    # or reuse an instance from an authenticated current-Regular review.
    _require(github._historical_contents is False and github._historical_allowed is False
             and github._ordinary_contents is False and github._actions_token is None)


def _main(github):
    _anonymous(github)
    head = github.ref(MAIN)
    _require(type(head) is str and COMMIT.fullmatch(head) is not None)
    return head


def _file(github, head, path, limit):
    _anonymous(github)
    result = github.file(head, path)
    _require(type(result) is tuple and len(result) == 2)
    blob, text = result
    _require(type(blob) is str and COMMIT.fullmatch(blob) is not None and type(text) is str)
    raw = text.encode("utf-8")
    _require(_bytes(raw, limit) and raw.endswith(b"\n") and b"\x00" not in raw
             and sha1(b"blob " + str(len(raw)).encode("ascii") + b"\x00" + raw).hexdigest() == blob)
    return raw


def _listed_expert(index, stem):
    text = index.decode("utf-8")
    header = "\n## Expert\n"
    _require(text.count(header) == 1)
    section = text.split(header, 1)[1].split("\n## ", 1)[0]
    target = f"cursors/{stem}.md"
    # Exact existing library's title link and image link, inside Expert only.
    _require(text.count(target) == 2 and section.count(target) == 2
             and section.count(f"]({target})") == 1
             and section.count(f'<a href="{target}">') == 1)


def _official_rows(github, release, stem):
    _anonymous(github)
    rows = github.assets(release)  # exact fixed-tag identity check in existing reader
    _require(type(rows) is list and len(rows) < SINGLE_RELEASE_PAGE)
    # A full 100-row page is not complete proof; never paginate or mint a token.
    seen_names, seen_ids, selected = set(), set(), {}
    names = {stem + ".png", stem + ".pointify"}
    for row in rows:
        _require(type(row) is dict and type(row.get("name")) is str
                 and ASSET_NAME.fullmatch(row["name"]) is not None
                 and type(row.get("id")) is int and row["id"] > 0
                 and row["name"] not in seen_names and row["id"] not in seen_ids)
        seen_names.add(row["name"])
        seen_ids.add(row["id"])
        if row["name"] in names:
            selected[row["name"]] = {key: row.get(key) for key in (
                "name", "id", "size", "digest", "state", "browser_download_url")}
    _require(set(selected) == names)
    return selected


def read_current_github_proof(source, github_factory, render_exact_detail, *, enabled=False):
    """Return the metadata proof from current Main, not a staged candidate.

    render_exact_detail is a trusted, independently rendered one-row detail
    from the same canonical writer (must not consume observed Markdown; must
    not claim a partial catalog is a complete snapshot). The ordinary existing
    writer publishes only a candidate, so missing current Main row, ledger,
    fixed-release metadata, or moderated detail all deny the share. No fallback
    by title, digest, a historical link, or an authenticated Regular token.
    """
    if enabled is not True:
        return None
    try:
        _require(callable(github_factory) and callable(render_exact_detail))
        stem, _, published = _source_stem(source)
        github = github_factory()
        head = _main(github)
        ledger = json.loads(_file(github, head, LEDGER, MAX_LEDGER_BYTES), object_pairs_hook=_pairs)
        _require(type(ledger) is dict and type(ledger.get("release")) is int and ledger["release"] > 0)
        release = ledger["release"]
        # Validate ledger schema and exact pair before any release inventory call.
        # This shape is a metadata-only ledger parse, not a release proof.
        rows = _ledger_rows(ReleaseMetadataReadback(release, ledger, {}, {}, b""))
        expected = {stem + ".png": source.digest,
                    stem + ".pointify": sha256(source.profile).hexdigest()}
        _require(all(name in rows and rows[name]["sha256"] == digest
                     for name, digest in expected.items()))
        _listed_expert(_file(github, head, INDEX, MAX_INDEX_BYTES), stem)
        detail = _file(github, head, f"{LIBRARY}/cursors/{stem}.md", MAX_DETAIL_BYTES)
        initial = _official_rows(github, release, stem)
        _verified_metadata_asset(rows, stem + ".png", source.png, initial[stem + ".png"])
        _verified_metadata_asset(rows, stem + ".pointify", source.profile, initial[stem + ".pointify"])
        writer_row = {"kind": "expert", "stem": stem, "caption": "Expert", "publishedAt": published}
        rendered = render_exact_detail(dict(writer_row), dict(expected))
        _require(_bytes(rendered, MAX_DETAIL_BYTES) and rendered == detail)
        final = _official_rows(github, release, stem)
        _require(final == initial and _main(github) == head)
        readback = ReleaseMetadataReadback(release, ledger, final[stem + ".png"],
                                           final[stem + ".pointify"], detail)
        verify_writer_receipt(source, readback, exact_writer_row=writer_row,
                              exact_rendered_detail=rendered)
        return readback, writer_row, rendered
    except Exception:
        # PublicGithub and canonical renderer have distinct unavailable types.
        # Fail closed; no raw response, retry, or credential fallback.
        return None
