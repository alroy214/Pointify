"""Durable two-phase Expert sequence for a closed, single-publication emulator fixture."""
from hashlib import sha256
import json
import os
import re

from account_erasure import Lease, Phase, Rejected
from erasure_store import FirestoreErasureStore, _JOB, _EXPERT, _VECTOR
from expert_atomic_retirement_demo import PIN_COLLECTION, _PIN_FIELDS, _WRITER_FIXTURE, retire_fixture
from expert_erasure_inventory import _COUNTS, _FEED
from expert_erasure_plan import _run_plan, DryExpertPlan, _PROJECT
from expert_private_chronology_demo import observe_private_boundary
from expert_retirement_receipt import COLLECTION, TrustedPreflight, _observe
from expert_retirement_seal_demo import SEAL_COLLECTION, _FIELDS as _SEAL_FIELDS, seal_fixture
from firestore_server import Firestore, STAMP
from legacy_expert_attribution import _JOBS, _PUBLIC, _REVIEWS, _SLOTS, _PROOF_FIELDS, _attribute, _is_id, _query

_PENDING = "expertV2DemoPendingAttribution"
_ELIGIBLE = "expertV2DemoPrivateMilestones"
_PRIVATE_CLEANUP_ROOT = "expertV2DemoPrivateCleanupReceipts"
_JOINED_ROOTS = frozenset(("designs", "pointifyPrivateBackups", "profiles", "handles",
                           "expertPresetBoard", "expertPresetEntitlements", "expertPresetRegistry",
                           "expertV2QuotaAccount", "expertV2QuotaCommunity",
                           "expertPublications", "expertCatalog", "expertStages", "expertStageLocks"))
_ROOTS = {_JOB, _EXPERT, _VECTOR, _COUNTS, _FEED, _JOBS, _PUBLIC, _REVIEWS, _SLOTS,
          _PENDING, _ELIGIBLE, PIN_COLLECTION, COLLECTION, SEAL_COLLECTION}


class ExpertSequenceDemo:
    """No worker timer, phase reordering, private cleanup or Auth call."""
    def __init__(self, db, store, *, generation, fake_writer_exclusive, joined_fixture=False):
        host = os.getenv("FIRESTORE_EMULATOR_HOST", "")
        expected = f"http://{host}/v1/projects/{_PROJECT}/databases/(default)/documents"
        if (not re.fullmatch(r"127\.0\.0\.1:[1-9][0-9]{0,4}", host)
                or type(db) is not Firestore or db.url != expected
                or type(store) is not FirestoreErasureStore or store._db is not db or store._demo is not True
                or type(generation) is not int or generation < 1 or not callable(fake_writer_exclusive)):
            raise Rejected("isolated fixture only")
        self.db, self.store, self.generation = db, store, generation
        self._exclusive = fake_writer_exclusive
        self._joined_fixture = joined_fixture is True

    def _context(self, lease, phase, *, include_private_cleanup=False):
        if (type(lease) is not Lease or type(lease.owner_uid) is not str
                or not re.fullmatch(r"fixture_[a-f0-9]{32}", lease.owner_uid)
                or lease.progress.phase is not phase or lease.progress.cursor is not None
                or lease.progress.blocked or self._exclusive(lease) is not True):
            raise Rejected("fixture phase or exclusive writer missing")
        self._roots(include_private_cleanup=include_private_cleanup)

    def _roots(self, *, include_private_cleanup=False):
        limit = len(_ROOTS | _JOINED_ROOTS | {_PRIVATE_CLEANUP_ROOT}) + 1 if self._joined_fixture else 20
        result = self.db.request("POST", ":listCollectionIds", {"pageSize": limit})
        names = result.get("collectionIds", [])
        if (result.get("nextPageToken") or type(names) is not list
                or any(type(k) is not str or k not in _ROOTS and not (include_private_cleanup is True
                       and k == _PRIVATE_CLEANUP_ROOT) and not (self._joined_fixture and k in _JOINED_ROOTS)
                       for k in names)):
            raise Rejected("unsupported fixture roots")

    def _bound(self, tx, lease):
        if (self.store.assert_current_in_transaction(tx, lease) != self.generation
                or self._exclusive(lease) is not True):
            raise Rejected("fixture lease or generation changed")

    def _phase_plan(self, lease, *, pending):
        db = self.db
        path = (_PENDING, lease.key)

        def populate(tx, plan, owner, evidence, snapshots, survivors, published):
            self._bound(tx, lease)
            # Intentionally one original known canonical record. Additional
            # jobs/reviews or unknown media cannot silently enter the fixture.
            if len(published) != 1 or len(evidence.jobs) != 1 or len(evidence.reviews) != 1 or len(evidence.media) != 1:
                return DryExpertPlan("unsupported_fixture_attribution_set"), []
            job, job_version, review_version = published[0]
            media, = evidence.media
            scoped = ((_JOBS, job), (_REVIEWS, job), (_PUBLIC, media), (_COUNTS, owner))
            if any([k for k, _ in _query(db, tx, c, ("__name__",), 2)] != [key] for c, key in scoped):
                return DryExpertPlan("unsupported_mixed_fixture_roots"), []
            public = snapshots[_PUBLIC][media]
            if "ownerKey" not in public.fields and self._joined_fixture:
                # Legacy is accepted only by the existing independent trusted
                # attribution proof; never backfill a marker or infer ownership.
                row, = db.read(tx, (_PUBLIC, media), mask=["status", "ownerKey", *_PROOF_FIELDS])
                if row is None or row.version != public.version:
                    return DryExpertPlan("legacy_public_changed"), []
                attribution = _attribute(db, tx, media, row.fields)
                if attribution.status != "legacy_owner_verified" or attribution.owner_key != owner:
                    return DryExpertPlan("unsupported_legacy_public_fixture"), []
            elif public.fields.get("ownerKey") != owner:
                return DryExpertPlan("unsupported_legacy_public_fixture"), []
            media_version = public.version
            identity = dict(schema=1, operation=lease.key, generation=self.generation)
            fingerprint = sha256(json.dumps([job, job_version, review_version, media, media_version],
                                            separators=(",", ":")).encode()).hexdigest()
            content = identity | {"attribution": fingerprint}
            current, = db.read(tx, path, mask=list(content))
            if pending:
                if current is None:
                    return DryExpertPlan("pending_attribution_checkpointed"), [db.write(path, content, exists=False)]
                return DryExpertPlan("pending_checkpoint_exists" if current.fields == content
                                     else "pending_attribution_changed"), []
            if current is None or current.fields != content:
                return DryExpertPlan("pending_attribution_missing_or_changed"), []
            pin_path = (PIN_COLLECTION, lease.key)
            pin, retired = db.read(tx, pin_path, (COLLECTION, lease.key), mask=list(_PIN_FIELDS) + ["pendingVersion", "pendingAttribution"])
            if retired is not None:
                return DryExpertPlan("public_receipt_already_exists"), []
            body = dict(writer=_WRITER_FIXTURE, generation=self.generation, operation=lease.key,
                        snapshot=plan.digest, successor=plan.successor_digest, ancestry=plan.attribution_digest,
                        pendingVersion=current.version, pendingAttribution=fingerprint)
            if pin is not None and pin.fields == body:
                return DryExpertPlan("public_already_pinned"), []
            return DryExpertPlan("public_preflight_pinned"), [
                db.write(pin_path, body, version=None if pin is None else pin.version,
                         exists=False if pin is None else None)
            ]

        return _run_plan(db, self.store, lease, self.generation, None, demo_transition=populate).status

    def preserve_pending(self, lease):
        self._context(lease, Phase.EXPERT_PENDING)
        return self._phase_plan(lease, pending=True)

    def _status(self, lease):
        def inspect(tx):
            self._bound(tx, lease)
            pending, pin, receipt, seal = self.db.read(
                tx, (_PENDING, lease.key), (PIN_COLLECTION, lease.key), (COLLECTION, lease.key),
                (SEAL_COLLECTION, lease.key), mask=list(_PIN_FIELDS) + ["attribution", "receiptVersion", "pendingVersion", "pendingAttribution"])
            if pending is None or not _is_id(pending.fields.get("attribution")):
                raise Rejected("missing durable pending checkpoint")
            if pin is None:
                if receipt is not None or seal is not None:
                    raise Rejected("public evidence without fixture pin")
                return (None, False, False), []
            if (pin.fields.get("writer") != _WRITER_FIXTURE or pin.fields.get("operation") != lease.key
                    or pin.fields.get("generation") != self.generation
                    or pin.fields.get("pendingVersion") != pending.version
                    or pin.fields.get("pendingAttribution") != pending.fields["attribution"]
                    or not all(_is_id(pin.fields.get(k)) for k in ("snapshot", "successor", "ancestry"))):
                raise Rejected("wrong public fixture pin")
            p = TrustedPreflight(*(pin.fields[k] for k in ("snapshot", "successor", "ancestry")))
            return (p, receipt is not None, seal is not None), []
        return self.db.transact(inspect, read_only=True)

    def advance_public(self, lease):
        """Exactly one requested synthetic successor; caller may reconstruct after any step."""
        self._context(lease, Phase.EXPERT_PUBLIC)
        p, retired, sealed = self._status(lease)
        if not retired:
            if sealed:
                raise Rejected("seal without public receipt")
            pin = self._phase_plan(lease, pending=False)
            if pin not in ("public_preflight_pinned", "public_already_pinned"):
                return pin
            return retire_fixture(self.db, self.store, lease, generation=self.generation)
        if not sealed:
            return seal_fixture(self.db, self.store, lease, generation=self.generation, preflight=p)
        return self._record_private_boundary(lease, p)

    def _record_private_boundary(self, lease, preflight):
        eligibility = observe_private_boundary(
            self.db, self.store, lease, original_generation=self.generation, preflight=preflight,
        )
        if eligibility.status != "eligible_for_private_rehearsal_only":
            return eligibility.status

        def persist(tx, receipt_version):
            self._bound(tx, lease)
            path = (_ELIGIBLE, lease.key)
            seal, prior, pending, pin = self.db.read(
                tx, (SEAL_COLLECTION, lease.key), path, (_PENDING, lease.key), (PIN_COLLECTION, lease.key),
                mask=list(_SEAL_FIELDS) + ["writer", "attribution", "pendingVersion", "pendingAttribution", "sealVersion"])
            expected = dict(schema=1, operation=lease.key, generation=self.generation,
                            snapshot=preflight.snapshot, successor=preflight.successor,
                            ancestry=preflight.ancestry, receiptVersion=receipt_version)
            if (seal is None or seal.fields != expected or pending is None
                    or not _is_id(pending.fields.get("attribution"))
                    or pin is None or pin.fields != {
                        k: expected[k] for k in ("operation", "generation", "snapshot", "successor", "ancestry")
                    } | {"writer": _WRITER_FIXTURE, "pendingVersion": pending.version,
                         "pendingAttribution": pending.fields["attribution"]}
                    or any(type(r.version) is not str or not STAMP.fullmatch(r.version) for r in (seal, pending))):
                return "seal_or_pending_changed", []
            body = expected | {"sealVersion": seal.version, "pendingVersion": pending.version}
            if prior is not None:
                return ("private_milestone_already_recorded" if prior.fields == body else "private_milestone_conflict"), []
            return "private_rehearsal_eligibility_recorded", [self.db.write(path, body, exists=False)]

        # Revalidate receipt/job/review in this same demo transaction; the
        # earlier exposed observation is not sufficient authorization.
        return _observe(self.db, self.store, lease, self.generation, preflight, demo_seal=persist)
