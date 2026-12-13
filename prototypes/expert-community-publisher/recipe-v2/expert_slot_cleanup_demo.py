"""One bounded owner mailbox cleanup step for closed disposable erasure only."""
import json
import re
from datetime import datetime, timezone
from hashlib import sha256

from account_erasure import Phase, Rejected
from expert_private_removal_demo import CLEANUP, remove_sealed_private_pair
from expert_retirement_receipt import COLLECTION as PUBLIC_RECEIPTS
from expert_retirement_sequence_demo import ExpertSequenceDemo, _PENDING
from firestore_server import FirestoreError, STAMP, Timestamp
from legacy_expert_attribution import _JOB, _SLOTS
from validate_recipe import validate_recipe

_SLOT = re.compile(r"(?:[1-9]|10)")
_HASH = re.compile(r"[a-f0-9]{64}")
# Reuse the sequence's existing permitted trusted root, not a new allowed root.
_STATE_DOMAIN = "pointify-demo-owner-mailbox-cas-v1:"


def _state_path(lease):
    return (_PENDING, sha256((_STATE_DOMAIN + lease.key).encode("ascii")).hexdigest())


def _children(db, path, allowed):
    result = db.request("POST", "/" + "/".join(path) + ":listCollectionIds", {"pageSize":2})
    ids = result.get("collectionIds", [])
    if (result.get("nextPageToken") or type(ids) is not list
            or any(type(x) is not str for x in ids) or len(set(ids)) != len(ids)
            or not set(ids) <= allowed):
        raise Rejected("unsupported mailbox descendants")


def _slots(demo, lease, tx):
    db = demo.db
    parent = (_SLOTS, lease.owner_uid)
    _children(db, parent, {"slots"})
    if db.read(tx, parent, mask=["__name__"])[0] is not None:
        raise Rejected("unsupported mailbox parent")
    owner_prefix = db.path((*parent, "slots")) + "/"
    query = {"from":[{"collectionId":"slots"}],"limit":11,
             "select":{"fields":[{"fieldPath":"__name__"}]}}
    results = db.request("POST", "/" + "/".join(parent) + ":runQuery",
                         {"structuredQuery":query,"transaction":tx})
    docs = [item["document"] for item in results if "document" in item]
    if len(docs) > 10:
        raise Rejected("too many mailbox rows")
    names, seen = [], set()
    for doc in docs:
        name = doc.get("name")
        if (type(name) is not str or not name.startswith(owner_prefix)
                or not _SLOT.fullmatch(name[len(owner_prefix):]) or name in seen):
            raise Rejected("unknown mailbox row")
        seen.add(name)
        names.append(name[len(owner_prefix):])
    paths = [(*parent, "slots", slot) for slot in sorted(names, key=int)]
    out = []
    owner_hash = sha256(lease.owner_uid.encode("ascii")).hexdigest()
    for path, doc in zip(paths, db.read(tx, *paths), strict=True):
        _children(db, path, set())
        if doc is None or not STAMP.fullmatch(doc.version) or doc.fields.keys() != {"ownerUid", "createdAt", "recipe"}:
            raise Rejected("invalid mailbox row")
        created = doc.fields["createdAt"]
        if (doc.fields.get("ownerUid") != lease.owner_uid or type(created) is not Timestamp
                or not STAMP.fullmatch(created.value)
                or datetime.fromisoformat(created.value.replace("Z","+00:00")) > datetime.fromtimestamp(demo.store._clock(), timezone.utc)):
            raise Rejected("invalid mailbox ownership or timestamp")
        validate_recipe(doc.fields["recipe"])
        rendered = sha256(f"{path[-1]}:{created.value}".encode("ascii")).hexdigest()
        out.append((path, doc.version, owner_hash + "-" + rendered))
    demo._bound(tx, lease)
    return out


def _snapshot(slots):
    # No recipe contents, raw owner id, slot id or createdAt remains in checkpoints.
    return sha256(json.dumps([(path[-1], version) for path, version, _ in slots],
                             separators=(",", ":")).encode("ascii")).hexdigest()


def _context(demo, lease, phase):
    if type(demo) is not ExpertSequenceDemo:
        raise Rejected("isolated sequence fixture required")
    demo._context(lease, phase, include_private_cleanup=True)


def stage_recipe_slots(demo, lease):
    """Record proof before either phase can delete original Expert source data."""
    _context(demo, lease, Phase.EXPERT_PENDING)
    db = demo.db
    key = _state_path(lease)

    def plan(tx):
        demo._bound(tx, lease)
        pending, existing = db.read(tx, (_PENDING,lease.key), key)
        if (pending is None or pending.fields.keys() != {"schema","operation","generation","attribution"}
                or type(pending.fields["schema"]) is not int or pending.fields["schema"] != 1
                or pending.fields["operation"] != lease.key or type(pending.fields["generation"]) is not int
                or pending.fields["generation"] != demo.generation or not STAMP.fullmatch(pending.version)
                or type(pending.fields["attribution"]) is not str or not _HASH.fullmatch(pending.fields["attribution"])):
            raise Rejected("pending Expert checkpoint missing")
        slots = _slots(demo, lease, tx)
        if not slots:
            raise Rejected("original mailbox absent before cleanup")
        checkpoint = {"schema":1,"operation":lease.key,"generation":demo.generation,
                      "pendingVersion":pending.version,"slotSnapshot":_snapshot(slots),"slotCount":len(slots),
                      "state":"pending"}
        if existing is not None:
            if existing.fields != checkpoint:
                raise Rejected("pending mailbox checkpoint changed")
            return "mailbox_preflight_replayed", []
        return "mailbox_preflight_recorded", [db.write(key, checkpoint, exists=False)]

    return db.transact(plan)


def _checkpoint(demo, lease, tx):
    demo._bound(tx, lease)
    db = demo.db
    pending, current, public = db.read(tx, (_PENDING,lease.key), _state_path(lease), (PUBLIC_RECEIPTS,lease.key))
    if (None in (pending,current,public) or not STAMP.fullmatch(current.version)
            or type(current.fields.get("schema")) is not int or current.fields["schema"] != 1
            or current.fields.get("operation") != lease.key or type(current.fields.get("generation")) is not int
            or current.fields["generation"] != demo.generation or current.fields.get("pendingVersion") != pending.version
            or type(current.fields.get("slotSnapshot")) is not str or not _HASH.fullmatch(current.fields["slotSnapshot"])
            or type(current.fields.get("slotCount")) is not int or not 1 <= current.fields["slotCount"] <= 10
            or public.fields.get("operation") != lease.key or public.fields.get("generation") != demo.generation
            or not STAMP.fullmatch(public.version)):
        raise Rejected("mailbox preflight missing or changed")
    fields = {"schema","operation","generation","pendingVersion","slotSnapshot","slotCount","state"}
    if current.fields.get("state") == "done":
        fields |= {"cleanupFingerprint","publicVersion"}
        if (current.fields.get("publicVersion") != public.version
                or type(current.fields.get("cleanupFingerprint")) is not str
                or not _HASH.fullmatch(current.fields["cleanupFingerprint"])):
            raise Rejected("mailbox completion proof changed")
    elif current.fields.get("state") != "pending":
        raise Rejected("unknown mailbox stage")
    if current.fields.keys() != fields:
        raise Rejected("unknown mailbox checkpoint schema")
    return current, public


def _cleanup_state(demo, lease, tx):
    checkpoint, _ = _checkpoint(demo, lease, tx)
    if checkpoint.fields["state"] != "done":
        return False
    if _slots(demo, lease, tx) or demo.db.read(tx, (CLEANUP,lease.key))[0] is not None:
        raise Rejected("mailbox retirement no longer clean")
    return True


def retire_recipe_slots_and_private_receipt(demo, lease):
    """Convert exact private evidence into a non-content milestone in the same CAS commit."""
    _context(demo, lease, Phase.EXPERT_PUBLIC)
    db = demo.db
    cleanup = (CLEANUP, lease.key)
    if db.transact(lambda tx: (_cleanup_state(demo, lease, tx), []), read_only=True):
        return "mailbox_cleanup_replayed"

    # Bracket the existing proof checker with exact receipt version. Read-only:
    # do not invoke #197 until the private pair checkpoint already exists.
    def capture(tx):
        _checkpoint(demo, lease, tx)
        row, = db.read(tx, cleanup)
        if row is None or not STAMP.fullmatch(row.version):
            raise Rejected("private cleanup not durable")
        return row.version, []

    observed = db.transact(capture, read_only=True)
    if remove_sealed_private_pair(demo, lease) != "private_pair_already_retired":
        raise Rejected("private pair absence not independently proven")

    def remove(tx):
        checkpoint, public = _checkpoint(demo, lease, tx)
        if checkpoint.fields["state"] != "pending":
            raise Rejected("mailbox cleanup changed")
        row, = db.read(tx, cleanup)
        if row is None or row.version != observed:
            raise Rejected("private cleanup receipt changed")
        _children(db, cleanup, set())
        slots = _slots(demo, lease, tx)
        if len(slots) != checkpoint.fields["slotCount"] or _snapshot(slots) != checkpoint.fields["slotSnapshot"]:
            raise Rejected("mailbox replaced after checkpoint")
        refs = public.fields.get("published")
        if (type(refs) is not list or len(refs) != 1 or type(refs[0]) is not dict
                or type(refs[0].get("job")) is not str or not _JOB.fullmatch(refs[0]["job"])
                or refs[0]["job"] not in {job for _,_,job in slots}):
            raise Rejected("sealed publication not linked to checkpointed mailbox")
        done = checkpoint.fields | {"state":"done","publicVersion":public.version,
                                   "cleanupFingerprint":sha256(observed.encode("ascii")).hexdigest()}
        writes = [{"delete":db.path(path),"currentDocument":{"updateTime":version}} for path,version,_ in slots]
        writes.append({"delete":db.path(cleanup),"currentDocument":{"updateTime":row.version}})
        writes.append(db.write(_state_path(lease), done, version=checkpoint.version))
        return "mailbox_and_private_receipt_retired", writes

    return db.transact(remove)


def observe_recipe_cleanup(demo, lease):
    """Read-only VERIFY receipt+slots check; does not verify full account or unlock Auth."""
    _context(demo, lease, Phase.VERIFY)
    return demo.db.transact(lambda tx:(_cleanup_state(demo, lease, tx),[]),read_only=True)
