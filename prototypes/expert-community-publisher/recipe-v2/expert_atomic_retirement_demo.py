"""Strictly synthetic atomic Expert V2 retirement rehearsal; no routes."""
import os
import re

from expert_erasure_plan import _COUNTS, _FEED, _PUBLIC, _PROJECT, DryExpertPlan, _run_plan
from expert_retirement_receipt import COLLECTION
from firestore_server import Firestore

PIN_COLLECTION = "expertV2DemoRetirementPins"
_WRITER_FIXTURE = "exclusive-synthetic-writer-v1"
_PIN_FIELDS = ("writer", "generation", "operation", "snapshot", "successor", "ancestry")


def retire_fixture(db, operations, lease, *, generation):
    """Use a fixture-owned preflight pin; no writer attestation in a real project."""
    from erasure_store import FirestoreErasureStore
    host = os.getenv("FIRESTORE_EMULATOR_HOST", "")
    expected = f"http://{host}/v1/projects/{_PROJECT}/databases/(default)/documents"
    if (not re.fullmatch(r"127\.0\.0\.1:[1-9][0-9]{0,4}", host)
            or type(db) is not Firestore or db.url != expected
            or type(operations) is not FirestoreErasureStore or operations._db is not db
            or operations._demo is not True
            or type(getattr(lease, "owner_uid", None)) is not str
            or not re.fullmatch(r"fixture_[a-f0-9]{32}", lease.owner_uid)):
        return "isolated_fixture_required"
    if getattr(getattr(lease, "progress", None), "phase", None) != "expert_public":
        return "unsupported_progress"

    def deny(status):
        return DryExpertPlan(status), []

    def check(tx, plan, owner, evidence, snapshots, survivors, published):
        receipt_path = (COLLECTION, lease.key)
        pin, prior = db.read(tx, (PIN_COLLECTION, lease.key), receipt_path, mask=list(_PIN_FIELDS))
        if prior is not None:
            return deny("retirement_already_recorded")
        if pin is None or pin.fields.get("writer") != _WRITER_FIXTURE:
            return deny("missing_fixture_writer_evidence")
        expected_pin = dict(writer=_WRITER_FIXTURE, generation=generation, operation=lease.key,
                            snapshot=plan.digest, successor=plan.successor_digest,
                            ancestry=plan.attribution_digest)
        if type(pin.fields.get("generation")) is not int or pin.fields != expected_pin:
            return deny("stale_fixture_preflight")
        if not published or not evidence.count_present:
            return deny("no_public_retirement_fixture")
        if operations.assert_current_in_transaction(tx, lease) != generation:
            return deny("generation_mismatch")

        def delete(collection, key):
            return {"delete": db.path((collection, key)),
                    "currentDocument": {"updateTime": snapshots[collection][key].version}}

        writes = [delete(_PUBLIC, media) for media in evidence.media]
        writes.append(delete(_COUNTS, owner))
        if evidence.recent:
            feed = db.write((_FEED, "recent"), {"ids": survivors},
                            version=snapshots[_FEED]["recent"].version)
            feed["updateMask"] = {"fieldPaths": ["ids"]}
            writes.append(feed)
        writes.append(db.write(receipt_path, dict(
            schema=1, operation=lease.key, generation=generation, snapshot=plan.digest,
            successor=plan.successor_digest, ancestry=plan.attribution_digest,
            published=[dict(job=key, jobVersion=j, reviewVersion=r) for key, j, r in published],
        ), exists=False))
        return DryExpertPlan("synthetic_retirement_committed"), writes

    return _run_plan(db, operations, lease, generation, None, demo_transition=check).status
