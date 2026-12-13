"""Narrow read-only account-data inventory for a disposable local Firestore."""
from dataclasses import dataclass
import os
import re

from erasure_store import _DEMO_PROJECT
from firestore_server import STAMP, Timestamp, decode_fields, encode

DEMO = "demo-pointify-vector-erase"
PAGE_MAX = 12
_UID = re.compile(r"[A-Za-z0-9_-]{1,128}")
_SEGMENT = re.compile(r"[A-Za-z0-9_-]{1,200}")
_HANDLE = re.compile(
    r"(cosmic|lunar|swift|amber|mint|nova|quiet|solar|pixel|misty|coral|cloud|glow|silver|frost|velvet)_"
    r"(otter|fox|owl|panda|gecko|moth|comet|mouse|finch|robot|quokka|koala|rabbit|whale|lynx|frog)_[0-9]{4}"
)
_STATUS = ("draft", "published", "hidden")
_DOC_META = ("ownerUid", "slot", "status")
# Exact #92 validReaction allowlist; #95 UI generates the same values.
_EMOJI = frozenset((
    '😍', '🔥', '👏', '🤩', '🎨', '💯', '😊', '😂', '🤣', '😁', '😃', '😄',
    '😆', '😅', '🙂', '🙃', '😉', '😌', '🥰', '😘', '😋', '😛', '😜', '🤪',
    '😎', '🤓', '🧐', '🤔', '🤭', '🤫', '🤗', '🫡', '😮', '😯', '😲', '🤯',
    '😳', '🥹', '🥺', '🫠', '😴', '😇', '🤠', '🥳', '🤡', '👻', '🤖', '👽',
    '👾', '💫', '✨', '⭐', '🌟', '⚡', '🌈', '☀️', '🌙', '🌞', '🌛', '🌜',
    '☁️', '⛄', '❄️', '🌊', '💧', '🍀', '🌻', '🌷', '🌸', '🌺', '🌼', '🌹',
    '🌿', '🍃', '🍁', '🌵', '🌴', '🪴', '🌱', '🪷', '🐱', '🐶', '🐭', '🐹',
    '🐰', '🦊', '🐻', '🐼', '🐨', '🐯', '🦁', '🐮', '🐷', '🐸', '🐵', '🐔',
    '🐧', '🐦', '🐤', '🦉', '🦆', '🦋', '🐝', '🐞', '🐢', '🐙', '🦑', '🐠',
    '🐟', '🐬', '🐳', '🦄', '🐲', '🦖', '🦕', '🦝', '🦦', '🦔', '🦩', '🦜',
    '🐈', '🐕', '👍', '👎', '👌', '✌️', '🤞', '🤟', '🤘', '🤙', '👈', '👉',
    '👆', '👇', '☝️', '✋', '🤚', '🖐️', '🖖', '👋', '🤝', '🙌', '👐', '🫶',
    '🙏', '💪', '💅', '👀', '🧠', '💎', '🏆', '🥇', '🥈', '🥉', '🏅', '🎖️',
    '🎉', '🎊', '🎁', '🎈', '🎀', '🎄', '🎃', '🪩', '🎵', '🎶', '🎸', '🎹',
    '🥁', '🎷', '🎺', '🎻', '🎧', '🎮', '🕹️', '🎲', '🧩', '🎯', '🏹', '🪄',
    '🖌️', '🖍️', '🖼️', '🖱️', '🖥️', '💻', '⌨️', '🛸', '🚀', '🛰️', '🪐', '🧭',
    '🔭', '🔬', '🧪', '💡', '🔋', '🧲', '🔑', '🔒', '🧸', '🪁', '🛼', '🛹',
    '🏄', '🏀', '⚽', '🎾', '🏐', '🏓', '🏸', '🥏', '⛳', '🧘', '💃', '🕺',
    '❤️', '🧡', '💛', '💚', '💙', '💜', '🤎', '🖤', '🤍', '🩷', '🩵', '🩶',
    '💖', '💗', '💓', '💕', '💞', '💝', '💘', '❣️', '💟', '🍕', '🍔', '🍟',
    '🌮', '🍿', '🍩', '🍪', '🍰', '🧁', '🍫', '🍬', '🍭', '🍉', '🍓', '🍒',
    '🍍', '🥑', '🍋', '🍎', '🍇', '🥝', '🥨', '🥐', '☕', '🍵', '🧋',
))


class InventoryUnavailable(RuntimeError):
    pass


@dataclass(frozen=True, slots=True)
class Roots:
    profile: tuple[str, ...] | None
    handles: tuple[tuple[str, ...], ...]
    designs: tuple[tuple[str, ...], ...]
    incomplete: tuple[str, ...]


@dataclass(frozen=True, slots=True)
class ReactionPage:
    authored: tuple[tuple[str, ...], ...]
    incomplete: tuple[str, ...]
    next_cursor: tuple[str, ...] | None


def _context(db, uid):
    host = os.getenv("FIRESTORE_EMULATOR_HOST", "")
    if (type(uid) is not str or not _UID.fullmatch(uid)
            or not re.fullmatch(r"127\.0\.0\.1:[1-9]\d{1,4}", host)
            or getattr(db, "url", None) not in {
                f"http://{host}/v1/projects/{project}/databases/(default)/documents"
                for project in (DEMO, _DEMO_PROJECT)
            }):
        raise InventoryUnavailable("isolated demo and synthetic subject required")


def _path(db, name):
    prefix = db.prefix + "/"
    if type(name) is not str or not name.startswith(prefix):
        raise InventoryUnavailable("unexpected database")
    path = tuple(name[len(prefix):].split("/"))
    if len(path) % 2 or len(path) > 12 or any(not _SEGMENT.fullmatch(x) for x in path):
        raise InventoryUnavailable("unsupported document path; inventory incomplete")
    return path


def _query(db, tx, collection, *, group=False, fields=(), limit, ownership=None, after=None):
    query = {
        "from": [{"collectionId": collection, "allDescendants": group}],
        "orderBy": [{"field": {"fieldPath": "__name__"}, "direction": "ASCENDING"}],
        "select": {"fields": [{"fieldPath": key} for key in fields]},
        "limit": limit,
    }
    if ownership is not None:
        field, uid = ownership
        query["where"] = {"fieldFilter": {"field": {"fieldPath": field}, "op": "EQUAL", "value": encode(uid)}}
    if after is not None:
        query["startAt"] = {"values": [{"referenceValue": db.path(after)}], "before": False}
    raw = db.request("POST", ":runQuery", {"structuredQuery": query, "transaction": tx})
    rows = [(_path(db, r["document"]["name"]), decode_fields(r["document"].get("fields", {})))
            for r in raw if "document" in r]
    paths = [path for path, _ in rows]
    if len(rows) > limit or paths != sorted(set(paths)) or (after is not None and paths and after >= paths[0]):
        raise InventoryUnavailable("unordered or unbounded inventory response")
    return rows


def _read(db, tx, *paths, mask=None):
    names = {db.path(path): path for path in paths}
    if not names:
        return {}
    body = {"documents": list(names), "transaction": tx}
    if mask is not None:
        body["mask"] = {"fieldPaths": list(mask)}
    responses = db.request("POST", ":batchGet", body)
    rows = {}
    seen = set()
    for response in responses:
        if "found" in response:
            found = response["found"]
            name, data = found["name"], decode_fields(found.get("fields", {}))
        else:
            name, data = response.get("missing"), None
        if name not in names or name in seen:
            raise InventoryUnavailable("inconsistent exact-owner read")
        seen.add(name)
        if data is not None:
            rows[names[name]] = data
    if seen != names.keys():
        raise InventoryUnavailable("incomplete exact-owner read")
    return rows


def _design(path, data):
    uid, slot = data.get("ownerUid"), data.get("slot")
    return (len(path) == 2 and path[0] == "designs" and type(uid) is str and _UID.fullmatch(uid)
            and slot in tuple(str(k) for k in range(1, 11)) and path[1] == f"{uid}_{slot}"
            and data.get("status") in _STATUS)


def inventory_roots(db, *, uid):
    """Inventory only profile and reciprocal handle, plus canonical vector root rows."""
    _context(db, uid)
    profile = ("profiles", uid)
    exact_designs = tuple(("designs", f"{uid}_{slot}") for slot in range(1, 11))

    def work(tx):
        reasons = set()
        profiles = _read(db, tx, profile, mask=("handle", "displayName"))
        claims = _query(db, tx, "handles", limit=2, fields=("uid",), ownership=("uid", uid))
        handles = ()
        found = profile in profiles
        if found:
            p = profiles[profile]
            handle = p.get("handle")
            expected = ("handles", handle)
            if (type(handle) is not str or not _HANDLE.fullmatch(handle) or p.get("displayName") != handle
                    or claims != [(expected, {"uid": uid})]):
                reasons.add("unmatched_profile_handle")
            else:
                # Require the exact uid-only claim schema; not just a projection.
                if _read(db, tx, expected).get(expected) != {"uid": uid}:
                    reasons.add("mixed_handle_claim")
                else:
                    handles = (expected,)
        elif claims:
            reasons.add("orphan_handle_claim")
        owned = _query(db, tx, "designs", limit=11, fields=_DOC_META, ownership=("ownerUid", uid))
        canonical = _read(db, tx, *exact_designs, mask=_DOC_META)
        designs = []
        for path, row in owned:
            if path not in canonical or not _design(path, row) or row.get("ownerUid") != uid:
                reasons.add("unknown_owned_design_path")
            else:
                designs.append(path)
        if {p for p, _ in owned} != canonical.keys():
            reasons.add("inconsistent_canonical_designs")
        if any(not _design(path, row) or row.get("ownerUid") != uid for path, row in canonical.items()):
            reasons.add("mixed_canonical_design")
        return Roots(profile if found else None, handles, tuple(designs), tuple(sorted(reasons))), []

    return db.transact(work, read_only=True)


def inventory_authored_reactions(db, *, uid, after=None, limit=PAGE_MAX):
    """Use bounded name-only group pages, then prove only this subject's authored rows."""
    _context(db, uid)
    if (type(limit) is not int or not 1 <= limit <= PAGE_MAX
            or (after is not None and (type(after) is not tuple or not 4 <= len(after) <= 12 or len(after) % 2
                                      or after[-2] != "reactions"
                                      or any(type(x) is not str or not _SEGMENT.fullmatch(x) for x in after)))):
        raise InventoryUnavailable("invalid bounded reaction cursor")

    def work(tx):
        rows = _query(db, tx, "reactions", group=True, limit=limit + 1, fields=("__name__",), after=after)
        page = [path for path, _ in rows[:limit]]
        reasons = set()
        exact = []
        for path in page:
            if len(path) != 4 or path[0] != "designs" or path[2] != "reactions":
                reasons.add("unknown_reaction_path")
            elif path[3] == uid:
                exact.append(path)
        parents = tuple(dict.fromkeys(path[:2] for path in exact))
        design_rows = _read(db, tx, *parents, mask=_DOC_META)
        # Only synthetic target-authored rows are read in full to establish
        # the exact legacy envelope; unrelated actors' content is never read.
        authored_rows = _read(db, tx, *exact)
        confirmed = []
        for path in exact:
            design = design_rows.get(path[:2])
            data = authored_rows.get(path)
            if design is None or not _design(path[:2], design):
                reasons.add("unknown_reaction_parent")
            elif (type(data) is not dict or data.keys() != {"emoji", "updatedAt"}
                  or type(data["emoji"]) is not str or data["emoji"] not in _EMOJI
                  or type(data["updatedAt"]) is not Timestamp or not STAMP.fullmatch(data["updatedAt"].value)):
                reasons.add("unknown_reaction_schema")
            else:
                confirmed.append(path)
        return ReactionPage(tuple(confirmed), tuple(sorted(reasons)), page[-1] if len(rows) > limit else None), []

    return db.transact(work, read_only=True)
