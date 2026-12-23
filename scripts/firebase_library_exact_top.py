"""Bounded internal gallery snapshots. No route, authorization, network publication or fallback."""
from dataclasses import dataclass
from hashlib import sha256
import json
import re
from concurrent.futures import ThreadPoolExecutor, wait
from threading import BoundedSemaphore
from time import monotonic
from urllib.error import URLError

from firebase_gallery_artifacts import _expert_png, profile_artifact
from firebase_gallery_catalog import Unavailable, timestamp
from firebase_gallery_projection import token
from firebase_gallery_vector import Unavailable as InvalidAsset
from firebase_library_source_snapshot import COLLECTIONS, PREFIX, SECONDS, _scan
from firebase_library_legacy_witness import read_public_legacy_vector, verify_legacy_public_guest
from firebase_library_visibility_review import _catalog_regular_links, _review_visible_sources
from firestore_server import FirestoreError, gallery_deadline_scope, gallery_read_deadline
from regular_firestore_contract import read_current_regular_catalog_assets

TOP = 3
EXPERT_MEDIA_COLLECTION = "expertV2PublicMedia"
EXPERT_MEDIA_MASK = (*COLLECTIONS[EXPERT_MEDIA_COLLECTION][1], "payload", "sha256")
EXPERT_ASSET_BATCH = 2
MAX_FILE_BYTES = 2_000_000
MAX_LIBRARY_BYTES = 64_000_000
STEM = re.compile(r"cursor-[a-f0-9]{64}")
HEX = re.compile(r"[a-f0-9]{64}")
LEGACY_EXPERT_MAX = 6  # Align eligible rows with the existing six-candidate discovery ceiling.
LEGACY_REGULAR_GUEST_MAX = 6  # Preserve the already deployed discovery / network ceiling.
GUEST_PROOF_WORKERS = 6
# A timed-out worker retains capacity until it actually exits. Never create an
# unbounded replacement pool while a previous read is still completing.
_GUEST_POOL = ThreadPoolExecutor(max_workers=GUEST_PROOF_WORKERS, thread_name_prefix="pointify-guest-proof")
_GUEST_CAPACITY = BoundedSemaphore(LEGACY_EXPERT_MAX + LEGACY_REGULAR_GUEST_MAX)
REGULAR_NUMBERED_CAPTION = re.compile(r"Pointer (?:[1-9]|10)")


def public_caption_allowed(kind, caption):
    if type(caption) is not str:
        return False
    if kind == "vector":
        return caption == "Vector" or REGULAR_NUMBERED_CAPTION.fullmatch(caption) is not None
    return kind == "expert" and caption == "Expert"


def _regular_public_caption(ident, source):
    # Copy only the canonical public slot title from this exact source revision.
    # Never derive it from stored profile metadata or arbitrary editor text.
    title = source.fields.get("title")
    expected = "Pointer " + ident.rsplit("_", 1)[-1]
    return title if title == expected and public_caption_allowed("vector", title) else "Vector"


def _verify_public_expert(guest_read, ident, item_png):
    if not callable(guest_read):
        raise Unavailable()
    png = guest_read(ident)
    if type(png) is not bytes or png != item_png:
        raise Unavailable()



class _LibraryWallDeadline(Unavailable):
    pass


class _LibraryGuestWorkerFailure(Unavailable):
    pass


class _LibraryGuestProofMismatch(Unavailable):
    pass


class LibraryCoverageUnavailable(Unavailable):
    """Public-safe aggregate reason only; never includes source identity."""


@dataclass(frozen=True, repr=False)
class ExactPublicGalleryItem:
    kind: str
    stem: str
    caption: str
    published_at: str | None
    png: bytes
    profile: bytes
    png_sha256: str
    profile_sha256: str


@dataclass(frozen=True, repr=False)
class PrivateExactGallerySnapshot:
    """Internal only: source revisions must not be serialized into a public bundle."""
    items: tuple
    winner_revisions: tuple


def _public_proof(snapshot):
    if (type(snapshot) is not PrivateExactGallerySnapshot
            or type(snapshot.items) is not tuple or type(snapshot.winner_revisions) is not tuple
            or len(snapshot.items) != len(snapshot.winner_revisions) or len(snapshot.items) > TOP):
        raise Unavailable()
    rows = []
    stems = set()
    for item, revision in zip(snapshot.items, snapshot.winner_revisions):
        if (type(item) is not ExactPublicGalleryItem or type(item.stem) is not str
                or STEM.fullmatch(item.stem) is None or item.stem in stems
                or not public_caption_allowed(item.kind, item.caption)
                or timestamp(revision) < timestamp(item.published_at)):
            raise Unavailable()
        _item(item.kind, item.stem, item.caption, item.published_at, item.png, item.profile,
              item.png_sha256, item.profile_sha256)
        stems.add(item.stem)
        rows.append([item.kind, item.stem, item.caption, item.published_at,
                     revision, item.png_sha256, item.profile_sha256])
    wire = json.dumps(rows, separators=(",", ":"), ensure_ascii=True).encode("ascii")
    return sha256(b"pointify-private-gallery-proof-v1\n" + wire).hexdigest()


def check_gallery_candidate(staged, read_fresh, *, applied_proof=None):
    """Pure decision; refresh must be the same authorized complete snapshot read.

    A matched proof is not publication authority or an atomic cross-service lock.
    Never invoke a writer or fall back to the staged bytes from this function.
    """
    try:
        if not callable(read_fresh) or (applied_proof is not None and (
                type(applied_proof) is not str or HEX.fullmatch(applied_proof) is None)):
            raise Unavailable()
        old = _public_proof(staged)
        fresh = read_fresh()
        now = _public_proof(fresh)
    except (Unavailable, FirestoreError, AttributeError, KeyError, OSError, OverflowError, TypeError, ValueError):
        return "preserve", None
    if old != now:
        return "rebuild", None
    if applied_proof == now:
        return "unchanged", now
    return "match_for_review", now


def _expert_rows(db, tx, ids, check):
    """Read homogeneous, exact, complete groups within the original snapshot."""
    for offset in range(0, len(ids), EXPERT_ASSET_BATCH):
        paths = tuple((EXPERT_MEDIA_COLLECTION, ident) for ident in ids[offset:offset + EXPERT_ASSET_BATCH])
        check()
        try:
            rows = db.read(tx, *paths, mask=list(EXPERT_MEDIA_MASK), require_complete=True)
        except FirestoreError as error:
            if error.code != "READ_CAP" or len(paths) == 1:
                raise
            rows = []
            for path in paths:
                check()
                single = db.read(tx, path, mask=list(EXPERT_MEDIA_MASK), require_complete=True)
                if len(single) != 1:
                    raise Unavailable()
                rows.extend(single)
        if len(rows) != len(paths):
            raise Unavailable()
        check()
        yield from zip((path[1] for path in paths), rows)


def _exact_expert(db, tx, source, ident, opaque, published, *, found=None):
    mask = COLLECTIONS[EXPERT_MEDIA_COLLECTION][1]
    if found is None:
        # Latest-three retains its former exact per-winner read.
        (current,) = db.read(
            tx, (EXPERT_MEDIA_COLLECTION, ident), mask=list(EXPERT_MEDIA_MASK), require_complete=True,
        )
    else:
        observed_ident, current = found
        if observed_ident != ident:
            raise Unavailable()
    if (current is None or current.version != source.version
            or {key: current.fields[key] for key in mask if key in current.fields} != source.fields
            or current.fields.get("status") != "published"
            or current.fields.get("publicationVisibility", "visible") != "visible"):
        raise Unavailable()
    # Existing Expert portable serializer wraps the already saved PNG; no decode-to-render or resize.
    png = _expert_png(current.fields)
    profile = profile_artifact("expert", current.fields, owner_visible=True)
    png_hex, profile_hex = sha256(png).hexdigest(), sha256(profile).hexdigest()
    stem = "cursor-" + sha256((opaque + png_hex + profile_hex).encode("ascii")).hexdigest()
    return _item("expert", stem, "Expert", published, png, profile, png_hex, profile_hex)


def _item(kind, stem, caption, published, png, profile, png_hex, profile_hex):
    if (type(png) is not bytes or not 1 <= len(png) <= MAX_FILE_BYTES
            or type(profile) is not bytes or not 1 <= len(profile) <= MAX_FILE_BYTES
            or sha256(png).hexdigest() != png_hex or sha256(profile).hexdigest() != profile_hex):
        raise Unavailable()
    return ExactPublicGalleryItem(kind, stem, caption, published, png, profile, png_hex, profile_hex)


def review_exact_public_top_three(db, *, cutoff, enabled=False, clock=monotonic):
    return review_exact_public_top_three_snapshot(db, cutoff=cutoff, enabled=enabled, clock=clock).items


def review_exact_public_top_three_snapshot(db, *, cutoff, enabled=False, clock=monotonic,
                                         note=lambda *_: None):
    """Call only with an already-authorized trusted Preview Firestore transport.

    Returns the whole bounded selection or raises. A capped/incomplete scan,
    unknown eligible date or winning missing asset never masquerades as empty.
    """
    return _review(db, cutoff=cutoff, enabled=enabled, clock=clock, whole=False, note=note)


def review_exact_public_library(db, *, cutoff, enabled=False, clock=monotonic, note=lambda *_: None,
                                read_legacy_assets=None, guest_read=None, expert_guest_read=None, read_legacy_asset_batch=None, discovery_factory=None):
    """Return complete library source evidence plus intended assets, in memory only.

    Release-confirmed asset digests are separate evidence; the payload map here
    is not proof that assets exist on GitHub. No owner ids or creator aliases.
    An eligible legacy row without canonical artifacts (or a stamp usable by
    that proof) rejects the entire snapshot, including rows outside top three.
    """
    return _review(
        db, cutoff=cutoff, enabled=enabled, clock=clock, whole=True, note=note,
        read_legacy_assets=read_legacy_assets, guest_read=guest_read, expert_guest_read=expert_guest_read,
        read_legacy_asset_batch=read_legacy_asset_batch, discovery_factory=discovery_factory,
    )


def _library_evidence(items):
    rows = {"vector": [], "expert": []}
    payloads = {}
    for row in items:
        rows[row.kind].append({
            "row": {"kind": row.kind, "stem": row.stem, "caption": row.caption, "publishedAt": row.published_at},
            "pngDigest": row.png_sha256, "profileDigest": row.profile_sha256,
        })
        payloads[row.stem + ".png"] = row.png
        payloads[row.stem + ".pointify"] = row.profile
    # Commit to the common sanitized projection, not a raw Firestore tx token
    # or a cut-off timestamp. Both rows were proved together by the caller.
    digest = sha256(json.dumps(rows, sort_keys=True, separators=(",", ":")).encode("ascii")).hexdigest()
    regular, expert = ({"revision": digest, "complete": True, "rows": rows[kind]} for kind in ("vector", "expert"))
    return regular, expert, payloads


def _guest_barrier(regular, expert, guest_read, expert_guest_read, check, *, deadline, clock=monotonic):
    """Independent guest lookups only; no authoritative transport reaches workers."""
    def attempt(kind, ident):
        try:
            check()
            with gallery_deadline_scope(deadline):
                if kind == "vector":
                    return (read_public_legacy_vector if guest_read is None else guest_read)(ident)
                if callable(expert_guest_read):
                    png = expert_guest_read(ident)
                    return png if type(png) is bytes and 1 <= len(png) <= MAX_FILE_BYTES else None
        except (Unavailable, InvalidAsset, OSError, KeyError, TypeError, ValueError):
            return None
        return None

    submitted = []
    slots = _GUEST_CAPACITY

    def submit(kind, key):
        check()
        if not slots.acquire(blocking=False):
            raise _LibraryGuestWorkerFailure()
        try:
            future = _GUEST_POOL.submit(attempt, kind, key)
        except BaseException:
            slots.release()
            raise
        # A canceled pending task or a finished running task frees its slot.
        future.add_done_callback(lambda _future: slots.release())
        submitted.append(future)
        return future

    try:
        first = {key: submit("vector", key) for key in regular}
        second = {key: submit("expert", key) for key in expert}
        if submitted:
            _, pending = wait(submitted, timeout=max(0, deadline - clock()))
            if pending:
                raise _LibraryWallDeadline()
        check()
        return ({key: task.result() for key, task in first.items()},
                {key: task.result() for key, task in second.items()})
    except (_LibraryWallDeadline, _LibraryGuestWorkerFailure):
        raise
    except Exception:
        raise _LibraryGuestWorkerFailure() from None
    finally:
        for future in submitted:
            future.cancel()  # Running workers keep capacity until their bounded read exits.


def _discover_guest_scope(db, check, *, include_regular):
    if getattr(db, "prefix", None) != PREFIX:
        raise Unavailable()

    def read(tx):
        rows = _scan(db, tx, "designs", check) if include_regular else ()
        links = _catalog_regular_links(db, tx, rows, check)
        regular = tuple(key for key, (head, _) in links.items() if head is None)
        expert = {
            row.name.rsplit("/", 1)[-1]: row
            for row in _scan(db, tx, EXPERT_MEDIA_COLLECTION, check)
            if row.published_at is None and row.fields.get("publicationVisibility", "visible") == "visible"
        }
        # Discovery is a bounded candidate set, not authority. Explicitly
        # excluded candidates can be denied by guest without leaking output.
        if len(regular) > LEGACY_REGULAR_GUEST_MAX or len(expert) > LEGACY_EXPERT_MAX:
            raise LibraryCoverageUnavailable("library-byte-limit")
        return (regular, expert), []

    return db.transact(read, read_only=True)


def _review(db, *, cutoff, enabled, clock, whole, note=lambda *_: None,
            read_legacy_assets=None, guest_read=None, expert_guest_read=None, read_legacy_asset_batch=None, discovery_factory=None):
    if (enabled is not True or getattr(db, "prefix", None) != PREFIX
            or (read_legacy_assets is not None and (not whole or not callable(read_legacy_assets)))
            or (read_legacy_asset_batch is not None and (not whole or not callable(read_legacy_asset_batch)
                                                        or read_legacy_assets is not None))
            or (expert_guest_read is not None and (not whole or not callable(expert_guest_read)))
            or (discovery_factory is not None and (not whole or not callable(discovery_factory)))):
        raise Unavailable()
    deadline = clock() + SECONDS
    shared = gallery_read_deadline()
    if shared is not None:
        deadline = min(deadline, shared)
    bracketed = discovery_factory is not None
    pre_regular, pre_expert, discovered_experts = {}, {}, {}

    def check():
        if clock() >= deadline:
            if bracketed:
                raise _LibraryWallDeadline()
            raise Unavailable()

    def read(tx):
        legacy = None if read_legacy_assets is None and read_legacy_asset_batch is None else {}
        sources = _review_visible_sources(
            db, tx, check, note=note, legacy_witnesses=legacy, guest_read=pre_regular.get if bracketed else guest_read,
            legacy_expert_full=whole, bracketed=bracketed,
        )
        legacy = legacy or {}
        note("publication-date")
        eligible = []
        legacy_expert = {}
        checkpoint = timestamp(cutoff)
        for kind, collection in (("vector", "designs"), ("expert", "expertV2PublicMedia")):
            for source in sources[collection]:
                check()
                ident = source.name.rsplit("/", 1)[-1]
                if kind == "vector" and ident in legacy:
                    moment = timestamp(source.published_at) if source.published_at is not None else None
                    if moment is not None and moment > checkpoint:
                        raise Unavailable()
                    order_key = sha256(("pointify-legacy-order-v1\n" + ident).encode("ascii")).hexdigest()
                    eligible.append((moment, kind, order_key, ident, source))
                    continue
                if whole and kind == "expert" and source.published_at is None:
                    # Eligibility and owner-generation proof already passed above.
                    if len(legacy_expert) >= LEGACY_EXPERT_MAX:
                        raise LibraryCoverageUnavailable("library-byte-limit")
                    order_key = sha256(("pointify-undated-expert-v1\n" + ident).encode("ascii")).hexdigest()
                    legacy_expert[ident] = None
                    eligible.append((None, kind, order_key, ident, source))
                    continue
                if whole and source.published_at is None:
                    raise LibraryCoverageUnavailable(f"{kind}-missing-published-at")
                moment = timestamp(source.published_at)
                if moment > checkpoint:
                    raise Unavailable()
                opaque = token(kind, ident, source.published_at)
                eligible.append((moment, kind, opaque, ident, source))
        eligible.sort(key=lambda item: (item[0] is not None, item[0] or ("", ""), item[1:3]), reverse=True)
        batched_regular = {}
        if legacy and read_legacy_asset_batch is not None:
            check()
            note("regular-legacy-sidecars")
            try:
                rows = read_legacy_asset_batch(db, tx, tuple(witness for _, witness in legacy.values()))
            except InvalidAsset:
                raise LibraryCoverageUnavailable("regular-canonical-proof-unavailable") from None
            if type(rows) is not tuple or len(rows) != len(legacy):
                raise Unavailable()
            batched_regular = dict(zip(legacy, rows))
            check()
        expert_ids = tuple(ident for _, kind, _, ident, _ in eligible if kind == "expert") if whole else ()
        expert_rows = _expert_rows(db, tx, expert_ids, check) if whole else None
        result, revisions = [], []
        total_bytes = 0
        for moment, kind, opaque, ident, source in (eligible if whole else eligible[:TOP]):
            check()
            published = f"{moment[0]}.{moment[1]}Z" if moment is not None else None
            note("expert-exact-asset" if kind == "expert" else "regular-exact-asset")
            if kind == "expert":
                item = _exact_expert(db, tx, source, ident, opaque, published,
                                     found=next(expert_rows) if whole else None)
                if ident in legacy_expert:
                    if bracketed and discovered_experts.get(ident) != source:
                        raise Unavailable()
                    _verify_public_expert(pre_expert.get if bracketed else expert_guest_read, ident, item.png)
                    legacy_expert[ident] = item.png
            else:
                try:
                    if ident in legacy:
                        witness = legacy[ident][1]
                        saved = (batched_regular[ident] if read_legacy_asset_batch is not None
                                 else read_legacy_assets(db, tx, witness))
                        if saved["profile"] != witness.profile or saved["profileSha256"] != witness.profile_sha256:
                            raise Unavailable()
                    else:
                        saved = read_current_regular_catalog_assets(
                            db, tx, ident, source_version=source.version, published_at=source.published_at,
                        )
                except InvalidAsset:
                    if whole:
                        raise LibraryCoverageUnavailable("regular-canonical-proof-unavailable") from None
                    raise
                descriptor = saved["descriptor"]
                if (saved["visibility"] != "current" or descriptor["kind"] != "vector"
                        or descriptor["caption"] != "Vector" or descriptor["publishedAt"] != published):
                    raise Unavailable()
                item = _item("vector", descriptor["stem"], _regular_public_caption(ident, source), published,
                             saved["png"], saved["profile"], saved["pngSha256"], saved["profileSha256"])
            if whole:
                total_bytes += len(item.png) + len(item.profile)
                if total_bytes > MAX_LIBRARY_BYTES:
                    raise LibraryCoverageUnavailable("library-byte-limit")
            result.append(item)
            if not whole:
                revisions.append(source.version)
            check()
        if len({item.stem for item in result}) != len(result):
            raise Unavailable()
        value = _library_evidence(result) if whole else PrivateExactGallerySnapshot(tuple(result), tuple(revisions))
        note("transaction-close")
        return (value, tuple(legacy.values()), tuple(legacy_expert.items())), []

    try:
        if bracketed:
            note("guest-discovery")
            regular_scope, discovered_experts = _discover_guest_scope(
                db, check, include_regular=bool(read_legacy_assets or read_legacy_asset_batch),
            )
            note("guest-before")
            pre_regular, pre_expert = _guest_barrier(
                regular_scope, discovered_experts, guest_read, expert_guest_read, check,
                deadline=deadline, clock=clock,
            )
            # Only the authoritative transaction gets this fresh transport.
            db = discovery_factory()
            if getattr(db, "prefix", None) != PREFIX:
                raise Unavailable()
        note("transaction-open")
        result, legacy, legacy_expert = db.transact(read, read_only=True)
        post_regular, post_expert = {}, {}
        if bracketed:
            note("guest-after")
            post_regular, post_expert = _guest_barrier(
                (witness.source_id for _, witness in legacy), (ident for ident, _ in legacy_expert),
                guest_read, expert_guest_read, check, deadline=deadline, clock=clock,
            )
        # No staged bytes leave the process until guest rules still attest the
        # exact same versions after the privileged transaction is closed.
        for source, witness in legacy:
            note("regular-visibility-proof")
            check()
            try:
                if verify_legacy_public_guest(source, guest_read=post_regular.get if bracketed else guest_read) != witness:
                    raise Unavailable()
            except (Unavailable, InvalidAsset, ValueError, KeyError, TypeError):
                if bracketed:
                    raise _LibraryGuestProofMismatch() from None
                raise
        for ident, png in legacy_expert:
            note("expert-visibility-proof")
            check()
            try:
                _verify_public_expert(post_expert.get if bracketed else expert_guest_read, ident, png)
            except Unavailable:
                if bracketed:
                    raise _LibraryGuestProofMismatch() from None
                raise
        check()
        return result
    except _LibraryWallDeadline:
        note(None, "library-wall-deadline")
        raise Unavailable() from None
    except _LibraryGuestWorkerFailure:
        note(None, "guest-worker-failed")
        raise Unavailable() from None
    except _LibraryGuestProofMismatch:
        note(None, "guest-proof-mismatch")
        raise Unavailable() from None
    except LibraryCoverageUnavailable as error:
        note(None, {
            "vector-missing-published-at": "missing-publication-date",
            "expert-missing-published-at": "missing-publication-date",
            "regular-canonical-proof-unavailable": "original-unavailable",
            "library-byte-limit": "read-limit",
        }.get(error.args[0] if len(error.args) == 1 else None, "unavailable"))
        raise
    except FirestoreError as error:
        note(None, {
            "UNAUTHENTICATED": "backend-access",
            "PERMISSION_DENIED": "backend-access",
            "READ_SCOPE": "local-scope",
            "READ_CAP": "read-limit",
            "DEADLINE_EXCEEDED": "read-timeout",
            "FAILED_PRECONDITION": "backend-precondition",
            "RESOURCE_EXHAUSTED": "backend-quota",
        }.get(error.code, "backend-error"))
        raise Unavailable() from None
    except OSError as error:
        timeout = isinstance(error, TimeoutError) or (
            isinstance(error, URLError) and isinstance(error.reason, TimeoutError)
        )
        note(None, "read-timeout" if timeout else "backend-transport")
        raise Unavailable() from None
    except (InvalidAsset, AttributeError, KeyError, OverflowError, TypeError, ValueError):
        raise Unavailable() from None
"""Bounded internal gallery snapshots. No route, authorization, network publication or fallback."""
from dataclasses import dataclass
from hashlib import sha256
import json
import re
from concurrent.futures import ThreadPoolExecutor, wait
from threading import BoundedSemaphore
from time import monotonic

from firebase_gallery_artifacts import _expert_png, profile_artifact
from firebase_gallery_catalog import Unavailable, timestamp
from firebase_gallery_projection import token
from firebase_gallery_vector import Unavailable as InvalidAsset
from firebase_library_source_snapshot import COLLECTIONS, PREFIX, SECONDS, _scan
from firebase_library_legacy_witness import read_public_legacy_vector, verify_legacy_public_guest
from firebase_library_visibility_review import _catalog_regular_links, _review_visible_sources
from firestore_server import FirestoreError, gallery_deadline_scope, gallery_read_deadline
from regular_firestore_contract import read_current_regular_catalog_assets

TOP = 3
EXPERT_MEDIA_COLLECTION = "expertV2PublicMedia"
EXPERT_MEDIA_MASK = (*COLLECTIONS[EXPERT_MEDIA_COLLECTION][1], "payload", "sha256")
EXPERT_ASSET_BATCH = 2
MAX_FILE_BYTES = 2_000_000
MAX_LIBRARY_BYTES = 64_000_000
STEM = re.compile(r"cursor-[a-f0-9]{64}")
HEX = re.compile(r"[a-f0-9]{64}")
LEGACY_EXPERT_MAX = 6  # Align eligible rows with the existing six-candidate discovery ceiling.
LEGACY_REGULAR_GUEST_MAX = 6  # Preserve the already deployed discovery / network ceiling.
GUEST_PROOF_WORKERS = 6
# A timed-out worker retains capacity until it actually exits. Never create an
# unbounded replacement pool while a previous read is still completing.
_GUEST_POOL = ThreadPoolExecutor(max_workers=GUEST_PROOF_WORKERS, thread_name_prefix="pointify-guest-proof")
_GUEST_CAPACITY = BoundedSemaphore(LEGACY_EXPERT_MAX + LEGACY_REGULAR_GUEST_MAX)
REGULAR_NUMBERED_CAPTION = re.compile(r"Pointer (?:[1-9]|10)")


def public_caption_allowed(kind, caption):
    if type(caption) is not str:
        return False
    if kind == "vector":
        return caption == "Vector" or REGULAR_NUMBERED_CAPTION.fullmatch(caption) is not None
    return kind == "expert" and caption == "Expert"


def _regular_public_caption(ident, source):
    # Copy only the canonical public slot title from this exact source revision.
    # Never derive it from stored profile metadata or arbitrary editor text.
    title = source.fields.get("title")
    expected = "Pointer " + ident.rsplit("_", 1)[-1]
    return title if title == expected and public_caption_allowed("vector", title) else "Vector"


def _verify_public_expert(guest_read, ident, item_png):
    if not callable(guest_read):
        raise Unavailable()
    png = guest_read(ident)
    if type(png) is not bytes or png != item_png:
        raise Unavailable()



class _LibraryWallDeadline(Unavailable):
    pass


class _LibraryGuestWorkerFailure(Unavailable):
    pass


class _LibraryGuestProofMismatch(Unavailable):
    pass


class LibraryCoverageUnavailable(Unavailable):
    """Public-safe aggregate reason only; never includes source identity."""


@dataclass(frozen=True, repr=False)
class ExactPublicGalleryItem:
    kind: str
    stem: str
    caption: str
    published_at: str | None
    png: bytes
    profile: bytes
    png_sha256: str
    profile_sha256: str


@dataclass(frozen=True, repr=False)
class PrivateExactGallerySnapshot:
    """Internal only: source revisions must not be serialized into a public bundle."""
    items: tuple
    winner_revisions: tuple


def _public_proof(snapshot):
    if (type(snapshot) is not PrivateExactGallerySnapshot
            or type(snapshot.items) is not tuple or type(snapshot.winner_revisions) is not tuple
            or len(snapshot.items) != len(snapshot.winner_revisions) or len(snapshot.items) > TOP):
        raise Unavailable()
    rows = []
    stems = set()
    for item, revision in zip(snapshot.items, snapshot.winner_revisions):
        if (type(item) is not ExactPublicGalleryItem or type(item.stem) is not str
                or STEM.fullmatch(item.stem) is None or item.stem in stems
                or not public_caption_allowed(item.kind, item.caption)
                or timestamp(revision) < timestamp(item.published_at)):
            raise Unavailable()
        _item(item.kind, item.stem, item.caption, item.published_at, item.png, item.profile,
              item.png_sha256, item.profile_sha256)
        stems.add(item.stem)
        rows.append([item.kind, item.stem, item.caption, item.published_at,
                     revision, item.png_sha256, item.profile_sha256])
    wire = json.dumps(rows, separators=(",", ":"), ensure_ascii=True).encode("ascii")
    return sha256(b"pointify-private-gallery-proof-v1\n" + wire).hexdigest()


def check_gallery_candidate(staged, read_fresh, *, applied_proof=None):
    """Pure decision; refresh must be the same authorized complete snapshot read.

    A matched proof is not publication authority or an atomic cross-service lock.
    Never invoke a writer or fall back to the staged bytes from this function.
    """
    try:
        if not callable(read_fresh) or (applied_proof is not None and (
                type(applied_proof) is not str or HEX.fullmatch(applied_proof) is None)):
            raise Unavailable()
        old = _public_proof(staged)
        fresh = read_fresh()
        now = _public_proof(fresh)
    except (Unavailable, FirestoreError, AttributeError, KeyError, OSError, OverflowError, TypeError, ValueError):
        return "preserve", None
    if old != now:
        return "rebuild", None
    if applied_proof == now:
        return "unchanged", now
    return "match_for_review", now


def _expert_rows(db, tx, ids, check):
    """Read homogeneous, exact, complete groups within the original snapshot."""
    for offset in range(0, len(ids), EXPERT_ASSET_BATCH):
        paths = tuple((EXPERT_MEDIA_COLLECTION, ident) for ident in ids[offset:offset + EXPERT_ASSET_BATCH])
        check()
        try:
            rows = db.read(tx, *paths, mask=list(EXPERT_MEDIA_MASK), require_complete=True)
        except FirestoreError as error:
            if error.code != "READ_CAP" or len(paths) == 1:
                raise
            rows = []
            for path in paths:
                check()
                single = db.read(tx, path, mask=list(EXPERT_MEDIA_MASK), require_complete=True)
                if len(single) != 1:
                    raise Unavailable()
                rows.extend(single)
        if len(rows) != len(paths):
            raise Unavailable()
        check()
        yield from zip((path[1] for path in paths), rows)


def _exact_expert(db, tx, source, ident, opaque, published, *, found=None):
    mask = COLLECTIONS[EXPERT_MEDIA_COLLECTION][1]
    if found is None:
        # Latest-three retains its former exact per-winner read.
        (current,) = db.read(
            tx, (EXPERT_MEDIA_COLLECTION, ident), mask=list(EXPERT_MEDIA_MASK), require_complete=True,
        )
    else:
        observed_ident, current = found
        if observed_ident != ident:
            raise Unavailable()
    if (current is None or current.version != source.version
            or {key: current.fields[key] for key in mask if key in current.fields} != source.fields
            or current.fields.get("status") != "published"
            or current.fields.get("publicationVisibility", "visible") != "visible"):
        raise Unavailable()
    # Existing Expert portable serializer wraps the already saved PNG; no decode-to-render or resize.
    png = _expert_png(current.fields)
    profile = profile_artifact("expert", current.fields, owner_visible=True)
    png_hex, profile_hex = sha256(png).hexdigest(), sha256(profile).hexdigest()
    stem = "cursor-" + sha256((opaque + png_hex + profile_hex).encode("ascii")).hexdigest()
    return _item("expert", stem, "Expert", published, png, profile, png_hex, profile_hex)


def _item(kind, stem, caption, published, png, profile, png_hex, profile_hex):
    if (type(png) is not bytes or not 1 <= len(png) <= MAX_FILE_BYTES
            or type(profile) is not bytes or not 1 <= len(profile) <= MAX_FILE_BYTES
            or sha256(png).hexdigest() != png_hex or sha256(profile).hexdigest() != profile_hex):
        raise Unavailable()
    return ExactPublicGalleryItem(kind, stem, caption, published, png, profile, png_hex, profile_hex)


def review_exact_public_top_three(db, *, cutoff, enabled=False, clock=monotonic):
    return review_exact_public_top_three_snapshot(db, cutoff=cutoff, enabled=enabled, clock=clock).items


def review_exact_public_top_three_snapshot(db, *, cutoff, enabled=False, clock=monotonic,
                                         note=lambda *_: None):
    """Call only with an already-authorized trusted Preview Firestore transport.

    Returns the whole bounded selection or raises. A capped/incomplete scan,
    unknown eligible date or winning missing asset never masquerades as empty.
    """
    return _review(db, cutoff=cutoff, enabled=enabled, clock=clock, whole=False, note=note)


def review_exact_public_library(db, *, cutoff, enabled=False, clock=monotonic, note=lambda *_: None,
                                read_legacy_assets=None, guest_read=None, expert_guest_read=None, read_legacy_asset_batch=None, discovery_factory=None):
    """Return complete library source evidence plus intended assets, in memory only.

    Release-confirmed asset digests are separate evidence; the payload map here
    is not proof that assets exist on GitHub. No owner ids or creator aliases.
    An eligible legacy row without canonical artifacts (or a stamp usable by
    that proof) rejects the entire snapshot, including rows outside top three.
    """
    return _review(
        db, cutoff=cutoff, enabled=enabled, clock=clock, whole=True, note=note,
        read_legacy_assets=read_legacy_assets, guest_read=guest_read, expert_guest_read=expert_guest_read,
        read_legacy_asset_batch=read_legacy_asset_batch, discovery_factory=discovery_factory,
    )


def _library_evidence(items):
    rows = {"vector": [], "expert": []}
    payloads = {}
    for row in items:
        rows[row.kind].append({
            "row": {"kind": row.kind, "stem": row.stem, "caption": row.caption, "publishedAt": row.published_at},
            "pngDigest": row.png_sha256, "profileDigest": row.profile_sha256,
        })
        payloads[row.stem + ".png"] = row.png
        payloads[row.stem + ".pointify"] = row.profile
    # Commit to the common sanitized projection, not a raw Firestore tx token
    # or a cut-off timestamp. Both rows were proved together by the caller.
    digest = sha256(json.dumps(rows, sort_keys=True, separators=(",", ":")).encode("ascii")).hexdigest()
    regular, expert = ({"revision": digest, "complete": True, "rows": rows[kind]} for kind in ("vector", "expert"))
    return regular, expert, payloads


def _guest_barrier(regular, expert, guest_read, expert_guest_read, check, *, deadline, clock=monotonic):
    """Independent guest lookups only; no authoritative transport reaches workers."""
    def attempt(kind, ident):
        try:
            check()
            with gallery_deadline_scope(deadline):
                if kind == "vector":
                    return (read_public_legacy_vector if guest_read is None else guest_read)(ident)
                if callable(expert_guest_read):
                    png = expert_guest_read(ident)
                    return png if type(png) is bytes and 1 <= len(png) <= MAX_FILE_BYTES else None
        except (Unavailable, InvalidAsset, OSError, KeyError, TypeError, ValueError):
            return None
        return None

    submitted = []
    slots = _GUEST_CAPACITY

    def submit(kind, key):
        check()
        if not slots.acquire(blocking=False):
            raise _LibraryGuestWorkerFailure()
        try:
            future = _GUEST_POOL.submit(attempt, kind, key)
        except BaseException:
            slots.release()
            raise
        # A canceled pending task or a finished running task frees its slot.
        future.add_done_callback(lambda _future: slots.release())
        submitted.append(future)
        return future

    try:
        first = {key: submit("vector", key) for key in regular}
        second = {key: submit("expert", key) for key in expert}
        if submitted:
            _, pending = wait(submitted, timeout=max(0, deadline - clock()))
            if pending:
                raise _LibraryWallDeadline()
        check()
        return ({key: task.result() for key, task in first.items()},
                {key: task.result() for key, task in second.items()})
    except (_LibraryWallDeadline, _LibraryGuestWorkerFailure):
        raise
    except Exception:
        raise _LibraryGuestWorkerFailure() from None
    finally:
        for future in submitted:
            future.cancel()  # Running workers keep capacity until their bounded read exits.


def _discover_guest_scope(db, check, *, include_regular):
    if getattr(db, "prefix", None) != PREFIX:
        raise Unavailable()

    def read(tx):
        rows = _scan(db, tx, "designs", check) if include_regular else ()
        links = _catalog_regular_links(db, tx, rows, check)
        regular = tuple(key for key, (head, _) in links.items() if head is None)
        expert = {
            row.name.rsplit("/", 1)[-1]: row
            for row in _scan(db, tx, EXPERT_MEDIA_COLLECTION, check)
            if row.published_at is None and row.fields.get("publicationVisibility", "visible") == "visible"
        }
        # Discovery is a bounded candidate set, not authority. Explicitly
        # excluded candidates can be denied by guest without leaking output.
        if len(regular) > LEGACY_REGULAR_GUEST_MAX or len(expert) > LEGACY_EXPERT_MAX:
            raise LibraryCoverageUnavailable("library-byte-limit")
        return (regular, expert), []

    return db.transact(read, read_only=True)


def _review(db, *, cutoff, enabled, clock, whole, note=lambda *_: None,
            read_legacy_assets=None, guest_read=None, expert_guest_read=None, read_legacy_asset_batch=None, discovery_factory=None):
    if (enabled is not True or getattr(db, "prefix", None) != PREFIX
            or (read_legacy_assets is not None and (not whole or not callable(read_legacy_assets)))
            or (read_legacy_asset_batch is not None and (not whole or not callable(read_legacy_asset_batch)
                                                        or read_legacy_assets is not None))
            or (expert_guest_read is not None and (not whole or not callable(expert_guest_read)))
            or (discovery_factory is not None and (not whole or not callable(discovery_factory)))):
        raise Unavailable()
    deadline = clock() + SECONDS
    shared = gallery_read_deadline()
    if shared is not None:
        deadline = min(deadline, shared)
    bracketed = discovery_factory is not None
    pre_regular, pre_expert, discovered_experts = {}, {}, {}

    def check():
        if clock() >= deadline:
            if bracketed:
                raise _LibraryWallDeadline()
            raise Unavailable()

    def read(tx):
        legacy = None if read_legacy_assets is None and read_legacy_asset_batch is None else {}
        sources = _review_visible_sources(
            db, tx, check, note=note, legacy_witnesses=legacy, guest_read=pre_regular.get if bracketed else guest_read,
            legacy_expert_full=whole, bracketed=bracketed,
        )
        legacy = legacy or {}
        note("publication-date")
        eligible = []
        legacy_expert = {}
        checkpoint = timestamp(cutoff)
        for kind, collection in (("vector", "designs"), ("expert", "expertV2PublicMedia")):
            for source in sources[collection]:
                check()
                ident = source.name.rsplit("/", 1)[-1]
                if kind == "vector" and ident in legacy:
                    moment = timestamp(source.published_at) if source.published_at is not None else None
                    if moment is not None and moment > checkpoint:
                        raise Unavailable()
                    order_key = sha256(("pointify-legacy-order-v1\n" + ident).encode("ascii")).hexdigest()
                    eligible.append((moment, kind, order_key, ident, source))
                    continue
                if whole and kind == "expert" and source.published_at is None:
                    # Eligibility and owner-generation proof already passed above.
                    if len(legacy_expert) >= LEGACY_EXPERT_MAX:
                        raise LibraryCoverageUnavailable("library-byte-limit")
                    order_key = sha256(("pointify-undated-expert-v1\n" + ident).encode("ascii")).hexdigest()
                    legacy_expert[ident] = None
                    eligible.append((None, kind, order_key, ident, source))
                    continue
                if whole and source.published_at is None:
                    raise LibraryCoverageUnavailable(f"{kind}-missing-published-at")
                moment = timestamp(source.published_at)
                if moment > checkpoint:
                    raise Unavailable()
                opaque = token(kind, ident, source.published_at)
                eligible.append((moment, kind, opaque, ident, source))
        eligible.sort(key=lambda item: (item[0] is not None, item[0] or ("", ""), item[1:3]), reverse=True)
        batched_regular = {}
        if legacy and read_legacy_asset_batch is not None:
            check()
            note("regular-legacy-sidecars")
            try:
                rows = read_legacy_asset_batch(db, tx, tuple(witness for _, witness in legacy.values()))
            except InvalidAsset:
                raise LibraryCoverageUnavailable("regular-canonical-proof-unavailable") from None
            if type(rows) is not tuple or len(rows) != len(legacy):
                raise Unavailable()
            batched_regular = dict(zip(legacy, rows))
            check()
        expert_ids = tuple(ident for _, kind, _, ident, _ in eligible if kind == "expert") if whole else ()
        expert_rows = _expert_rows(db, tx, expert_ids, check) if whole else None
        result, revisions = [], []
        total_bytes = 0
        for moment, kind, opaque, ident, source in (eligible if whole else eligible[:TOP]):
            check()
            published = f"{moment[0]}.{moment[1]}Z" if moment is not None else None
            note("expert-exact-asset" if kind == "expert" else "regular-exact-asset")
            if kind == "expert":
                item = _exact_expert(db, tx, source, ident, opaque, published,
                                     found=next(expert_rows) if whole else None)
                if ident in legacy_expert:
                    if bracketed and discovered_experts.get(ident) != source:
                        raise Unavailable()
                    _verify_public_expert(pre_expert.get if bracketed else expert_guest_read, ident, item.png)
                    legacy_expert[ident] = item.png
            else:
                try:
                    if ident in legacy:
                        witness = legacy[ident][1]
                        saved = (batched_regular[ident] if read_legacy_asset_batch is not None
                                 else read_legacy_assets(db, tx, witness))
                        if saved["profile"] != witness.profile or saved["profileSha256"] != witness.profile_sha256:
                            raise Unavailable()
                    else:
                        saved = read_current_regular_catalog_assets(
                            db, tx, ident, source_version=source.version, published_at=source.published_at,
                        )
                except InvalidAsset:
                    if whole:
                        raise LibraryCoverageUnavailable("regular-canonical-proof-unavailable") from None
                    raise
                descriptor = saved["descriptor"]
                if (saved["visibility"] != "current" or descriptor["kind"] != "vector"
                        or descriptor["caption"] != "Vector" or descriptor["publishedAt"] != published):
                    raise Unavailable()
                item = _item("vector", descriptor["stem"], _regular_public_caption(ident, source), published,
                             saved["png"], saved["profile"], saved["pngSha256"], saved["profileSha256"])
            if whole:
                total_bytes += len(item.png) + len(item.profile)
                if total_bytes > MAX_LIBRARY_BYTES:
                    raise LibraryCoverageUnavailable("library-byte-limit")
            result.append(item)
            if not whole:
                revisions.append(source.version)
            check()
        if len({item.stem for item in result}) != len(result):
            raise Unavailable()
        value = _library_evidence(result) if whole else PrivateExactGallerySnapshot(tuple(result), tuple(revisions))
        note("transaction-close")
        return (value, tuple(legacy.values()), tuple(legacy_expert.items())), []

    try:
        if bracketed:
            note("guest-discovery")
            regular_scope, discovered_experts = _discover_guest_scope(
                db, check, include_regular=bool(read_legacy_assets or read_legacy_asset_batch),
            )
            note("guest-before")
            pre_regular, pre_expert = _guest_barrier(
                regular_scope, discovered_experts, guest_read, expert_guest_read, check,
                deadline=deadline, clock=clock,
            )
            # Only the authoritative transaction gets this fresh transport.
            db = discovery_factory()
            if getattr(db, "prefix", None) != PREFIX:
                raise Unavailable()
        note("transaction-open")
        result, legacy, legacy_expert = db.transact(read, read_only=True)
        post_regular, post_expert = {}, {}
        if bracketed:
            note("guest-after")
            post_regular, post_expert = _guest_barrier(
                (witness.source_id for _, witness in legacy), (ident for ident, _ in legacy_expert),
                guest_read, expert_guest_read, check, deadline=deadline, clock=clock,
            )
        # No staged bytes leave the process until guest rules still attest the
        # exact same versions after the privileged transaction is closed.
        for source, witness in legacy:
            note("regular-visibility-proof")
            check()
            try:
                if verify_legacy_public_guest(source, guest_read=post_regular.get if bracketed else guest_read) != witness:
                    raise Unavailable()
            except (Unavailable, InvalidAsset, ValueError, KeyError, TypeError):
                if bracketed:
                    raise _LibraryGuestProofMismatch() from None
                raise
        for ident, png in legacy_expert:
            note("expert-visibility-proof")
            check()
            try:
                _verify_public_expert(post_expert.get if bracketed else expert_guest_read, ident, png)
            except Unavailable:
                if bracketed:
                    raise _LibraryGuestProofMismatch() from None
                raise
        check()
        return result
    except _LibraryWallDeadline:
        note(None, "library-wall-deadline")
        raise Unavailable() from None
    except _LibraryGuestWorkerFailure:
        note(None, "guest-worker-failed")
        raise Unavailable() from None
    except _LibraryGuestProofMismatch:
        note(None, "guest-proof-mismatch")
        raise Unavailable() from None
    except LibraryCoverageUnavailable as error:
        note(None, {
            "vector-missing-published-at": "missing-publication-date",
            "expert-missing-published-at": "missing-publication-date",
            "regular-canonical-proof-unavailable": "original-unavailable",
            "library-byte-limit": "read-limit",
        }.get(error.args[0] if len(error.args) == 1 else None, "unavailable"))
        raise
    except FirestoreError as error:
        note(None, {
            "UNAUTHENTICATED": "backend-access",
            "PERMISSION_DENIED": "backend-access",
            "READ_SCOPE": "local-scope",
            "READ_CAP": "read-limit",
            "DEADLINE_EXCEEDED": "read-timeout",
            "FAILED_PRECONDITION": "backend-precondition",
            "RESOURCE_EXHAUSTED": "backend-quota",
        }.get(error.code, "backend-error"))
        raise Unavailable() from None
    except OSError:
        note(None, "backend-transport")
        raise Unavailable() from None
    except (InvalidAsset, AttributeError, KeyError, OverflowError, TypeError, ValueError):
        raise Unavailable() from None
