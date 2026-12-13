"""Read-only bounded census of exact subject star paths below vector roots."""
from dataclasses import dataclass
import os
import re
from urllib.parse import urlencode

from erasure_store import _DEMO_PROJECT
from firestore_server import STAMP, decode_fields
from vector_erasure_inventory import _design

DEMO = "demo-pointify-star-orphans"
MAX_PAGE = 8
_UID = re.compile(r"[A-Za-z0-9_-]{1,128}")
_VECTOR = re.compile(r"([A-Za-z0-9_-]{1,128})_([1-9]|10)")
_TOKEN = re.compile(r"[A-Za-z0-9_+/=-]{1,768}")


class CensusIncomplete(RuntimeError):
    pass


@dataclass(frozen=True, slots=True)
class Finding:
    path: tuple[str, ...]
    state: str
    parent_scope: str


@dataclass(frozen=True, slots=True)
class CensusPage:
    scanned: int
    findings: tuple[Finding, ...]
    next_cursor: str | None


def _incomplete():
    raise CensusIncomplete("orphan census incomplete")


def _loopback(db, uid):
    host = os.getenv("FIRESTORE_EMULATOR_HOST", "")
    if (type(uid) is not str or not _UID.fullmatch(uid)
            or re.fullmatch(r"127\.0\.0\.1:[1-9]\d{1,4}", host) is None
            or getattr(db, "url", None) not in {
                f"http://{host}/v1/projects/{project}/databases/(default)/documents"
                for project in (DEMO, _DEMO_PROJECT)
            }):
        _incomplete()


def _safe_token(value):
    return type(value) is str and _TOKEN.fullmatch(value) is not None


def _design_roots(db, after, limit):
    args = [("pageSize", limit), ("showMissing", "true")]
    args.extend(("mask.fieldPaths", name) for name in ("ownerUid", "slot", "status"))
    if after is not None:
        args.append(("pageToken", after))
    result = db.request("GET", "/designs?" + urlencode(args))
    if type(result) is not dict:
        _incomplete()
    rows, cursor = result.get("documents", []), result.get("nextPageToken")
    if type(rows) is not list or len(rows) > limit:
        _incomplete()
    if cursor is not None and (not _safe_token(cursor) or cursor == after or not rows):
        _incomplete()
    return rows, cursor


def _star_exists(db, tx, paths):
    if not paths:
        return set()
    by_path = {db.path(path): path for path in paths}
    seen, existing = set(), set()
    rows = db.request("POST", ":batchGet",
                      {"documents": list(by_path), "transaction": tx, "mask": {"fieldPaths": ["createdAt"]}})
    for row in rows:
        found = row.get("found")
        name = found.get("name") if found else row.get("missing")
        if name not in by_path or name in seen:
            _incomplete()
        seen.add(name)
        if found:
            timestamp = found.get("updateTime")
            if type(timestamp) is not str or not STAMP.fullmatch(timestamp):
                _incomplete()
            existing.add(by_path[name])
    if seen != by_path.keys():
        _incomplete()
    return existing


def _child_present(db, path):
    result = db.request("POST", "/" + "/".join(path) + ":listCollectionIds", {"pageSize": 1})
    if type(result) is not dict:
        _incomplete()
    names, cursor = result.get("collectionIds", []), result.get("nextPageToken")
    if type(names) is not list or len(names) > 1 or any(type(n) is not str or not n for n in names):
        _incomplete()
    if cursor is not None and (not _safe_token(cursor) or not names):
        _incomplete()
    return bool(names)


def census_page(db, *, uid, after=None, limit=MAX_PAGE, include_reaction_descendants=False):
    """Internal synthetic observation only; not an absence or deletion claim."""
    _loopback(db, uid)
    if type(include_reaction_descendants) is not bool:
        _incomplete()
    if type(limit) is not int or not 1 <= limit <= MAX_PAGE or (after is not None and not _safe_token(after)):
        _incomplete()
    rows, next_cursor = _design_roots(db, after, limit)
    findings, subjects, seen, last = [], {}, set(), None
    for row in rows:
        if type(row) is not dict:
            _incomplete()
        name = row.get("name")
        if type(name) is not str or "/" not in name:
            _incomplete()
        key = name.rsplit("/", 1)[-1]
        # Reject response scope drift or an unordered/repeated cursor page.
        if (not key or key in seen or name != db.prefix + "/designs/" + key
                or (last is not None and key <= last)):
            _incomplete()
        seen.add(key)
        last = key
        root = ("designs", key)
        match = _VECTOR.fullmatch(key)
        if not match:
            findings.append(Finding(("designs",), "unsupported_vector_path", "unknown"))
            continue
        if "updateTime" not in row and "createTime" not in row and not row.get("fields"):
            # A Firestore phantom root can have descendants, but an absent
            # vector document cannot prove the identity encoded in its ID.
            scope = "unknown"
            findings.append(Finding(root, "missing_vector_parent", scope))
        else:
            stamp = row.get("updateTime")
            try:
                data = decode_fields(row["fields"])
            except (KeyError, TypeError, ValueError):
                data = {}
            if type(stamp) is not str or not STAMP.fullmatch(stamp) or not _design(root, data):
                findings.append(Finding(root, "mixed_vector_parent", "unknown"))
                continue
            scope = "subject" if data["ownerUid"] == uid else "neighbor"
        subjects[(*root, "stars", uid)] = scope

    existing = db.transact(lambda tx: (_star_exists(db, tx, subjects), []), read_only=True) if subjects else set()
    for path, scope in subjects.items():
        if _child_present(db, path):
            state = "descendants_under_star" if path in existing else "orphan_under_missing_star"
            findings.append(Finding(path, state, scope))
        reaction = (*path[:2], "reactions", uid)
        if include_reaction_descendants and _child_present(db, reaction):
            findings.append(Finding(reaction, "descendants_under_reaction_path", scope))
    return CensusPage(len(rows), tuple(findings), next_cursor)
