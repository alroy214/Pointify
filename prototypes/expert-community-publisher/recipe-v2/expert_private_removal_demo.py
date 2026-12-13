"""Delete only the exact sealed Expert job/review in a disposable fixture."""
from hashlib import sha256

from account_erasure import Phase, Rejected
from expert_atomic_retirement_demo import PIN_COLLECTION, _WRITER_FIXTURE
from expert_erasure_inventory import _COUNTS, _FEED, MAX_ROWS
from expert_erasure_plan import _attribution_digest
from expert_retirement_receipt import COLLECTION, _observe
from expert_retirement_seal_demo import SEAL_COLLECTION
from expert_retirement_sequence_demo import ExpertSequenceDemo, _ELIGIBLE, _PENDING, _PRIVATE_CLEANUP_ROOT
from firestore_server import FirestoreError, STAMP
from legacy_expert_attribution import _is_id, _JOB, _JOBS, _PUBLIC, _REVIEWS, _UID, _query

CLEANUP = _PRIVATE_CLEANUP_ROOT
_RECEIPT_FIELDS = ("schema", "operation", "generation", "snapshot", "successor", "ancestry", "published")
_SEAL_FIELDS = (*_RECEIPT_FIELDS[:-1], "receiptVersion")
_MILESTONE_FIELDS = (*_SEAL_FIELDS, "sealVersion", "pendingVersion")
_PROOF_FIELDS = (*_MILESTONE_FIELDS, "milestoneVersion")


def remove_sealed_private_pair(demo, lease):
    """A positive status retires only two synthetic evidence records, not an account."""
    if type(demo) is not ExpertSequenceDemo:
        raise Rejected("isolated sequence fixture required")
    # Preserve #196's closed root guard, allowing only this extra exact receipt root.
    demo._context(lease, Phase.EXPERT_PUBLIC, include_private_cleanup=True)
    db = demo.db
    preflight, public_retired, sealed = demo._status(lease)
    if not public_retired or not sealed:
        return "public_retirement_not_sealed"
    owner = sha256(lease.owner_uid.encode()).hexdigest()
    cleanup = (CLEANUP, lease.key)

    def evidence(tx):
        demo._bound(tx, lease)
        seal, receipt, milestone, pending, pin, checkpoint = db.read(
            tx, (SEAL_COLLECTION, lease.key), (COLLECTION, lease.key), (_ELIGIBLE, lease.key),
            (_PENDING, lease.key), (PIN_COLLECTION, lease.key), cleanup,
            mask=list(_PROOF_FIELDS) + ["published", "pendingAttribution", "attribution", "writer"],
        )
        if None in (seal, receipt, milestone, pending, pin):
            raise Rejected("private milestone proof unavailable")
        shared = dict(schema=1, operation=lease.key, generation=demo.generation,
                      snapshot=preflight.snapshot, successor=preflight.successor, ancestry=preflight.ancestry)
        bound = shared | {"receiptVersion": receipt.version}
        expected_milestone = bound | {"sealVersion": seal.version, "pendingVersion": pending.version}
        refs = receipt.fields.get("published")
        if (seal.fields != bound or milestone.fields != expected_milestone
                or {name: receipt.fields.get(name) for name in shared} != shared
                or any(type(row.fields.get(field)) is not int for row in (seal, receipt, milestone)
                       for field in ("schema", "generation"))
                or pin.fields != {k: shared[k] for k in ("operation", "generation", "snapshot", "successor", "ancestry")}
                | {"writer": _WRITER_FIXTURE, "pendingVersion": pending.version,
                   "pendingAttribution": pending.fields.get("attribution")}
                or type(refs) is not list or len(refs) != 1
                or any(type(row.version) is not str or not STAMP.fullmatch(row.version)
                       for row in (receipt, seal, pending, milestone))):
            raise Rejected("private milestone evidence changed")
        ref, = refs
        if (type(ref) is not dict or set(ref) != {"job", "jobVersion", "reviewVersion"}
                or type(ref["job"]) is not str or not (match := _JOB.fullmatch(ref["job"]))
                or match[1] != owner
                or any(type(ref[k]) is not str or not STAMP.fullmatch(ref[k]) for k in ("jobVersion", "reviewVersion"))
                or _attribution_digest(preflight.snapshot, [(ref["job"], ref["jobVersion"], ref["reviewVersion"])])
                != preflight.ancestry):
            raise Rejected("unproven private pair")
        job = (_JOBS, ref["job"])
        review = (_REVIEWS, ref["job"])
        # listCollectionIds cannot share the transaction; the exact exclusive
        # demo writer declaration is required around each bounded child read.
        for path in (job, review, cleanup):
            result = db.request("POST", "/" + "/".join(path) + ":listCollectionIds", {"pageSize": 1})
            if type(result) is not dict or result.get("nextPageToken") or result.get("collectionIds", []) != []:
                raise Rejected("unknown fixture descendants")
        demo._bound(tx, lease)
        media_id = sha256(ref["job"].encode()).hexdigest()
        media, count, feed = db.read(tx, (_PUBLIC, media_id), (_COUNTS, owner), (_FEED, "recent"),
                                     mask=["status", "active", "ids"])
        ids = [] if feed is None else feed.fields.get("ids")
        if (media is not None or count is not None or type(ids) is not list or len(ids) > 20
                or any(not _is_id(k) for k in ids) or len(ids) != len(set(ids)) or media_id in ids):
            raise Rejected("public retirement no longer verifiable")
        scoped = []
        for collection, field, expected in ((_JOBS, "owner", owner), (_REVIEWS, "ownerUid", lease.owner_uid)):
            rows = _query(db, tx, collection, (field,), MAX_ROWS + 1)
            if len(rows) > MAX_ROWS:
                raise Rejected("unbounded Expert private collection")
            for key, metadata in rows:
                match = _JOB.fullmatch(key)
                claimed = metadata.get(field)
                if (not match or type(claimed) is not str
                        or (field == "owner" and claimed != match[1])
                        or (field == "ownerUid" and (not _UID.fullmatch(claimed)
                            or sha256(claimed.encode()).hexdigest() != match[1]))):
                    raise Rejected("unknown Expert private collection shape")
            owned = [k for k, r in rows if k.startswith(owner + "-") or r[field] == expected]
            scoped.append(owned)
        stored_job, stored_review = db.read(tx, job, review, mask=["ownerUid", "owner", "publicationId", "status"])
        record = expected_milestone | {"milestoneVersion": milestone.version}
        if checkpoint is not None:
            if (checkpoint.fields != record or any(type(checkpoint.fields.get(k)) is not int
                                                    for k in ("schema", "generation"))
                    or stored_job is not None or stored_review is not None or any(scoped)):
                raise Rejected("private cleanup checkpoint conflict")
            return "private_pair_already_retired", None
        if (stored_job is None or stored_review is None or scoped != [[ref["job"]], [ref["job"]]]
                or stored_job.version != ref["jobVersion"] or stored_review.version != ref["reviewVersion"]
                or stored_job.fields != {"owner": owner, "publicationId": media_id, "status": "published"}
                or stored_review.fields != {"ownerUid": lease.owner_uid}):
            raise Rejected("original owner pair absent, changed or unbounded")
        return "private_pair_ready", (record, job, stored_job, review, stored_review)

    def check_replay(tx):
        state, _ = evidence(tx)
        return state, []

    def remove(tx, receipt_version):
        state, payload = evidence(tx)
        if state != "private_pair_ready":
            return state, []
        record, job, job_row, review, review_row = payload
        if record["receiptVersion"] != receipt_version:
            raise Rejected("receipt changed")
        return "synthetic_private_pair_retired", [
            {"delete": db.path(path), "currentDocument": {"updateTime": row.version}}
            for path, row in ((job, job_row), (review, review_row))
        ] + [db.write(cleanup, record, exists=False)]

    try:
        state = db.transact(check_replay, read_only=True)
        if state == "private_pair_already_retired":
            return state
        return _observe(db, demo.store, lease, demo.generation, preflight, demo_seal=remove)
    except (Rejected, FirestoreError, KeyError, TypeError, ValueError):
        return "private_pair_unverified"
