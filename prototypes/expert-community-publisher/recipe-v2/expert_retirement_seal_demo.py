"""Fixture-only durable handoff before Expert attribution receipts are removed."""
import os
import re

from expert_erasure_plan import _PROJECT
from expert_atomic_retirement_demo import PIN_COLLECTION, _PIN_FIELDS, _WRITER_FIXTURE
from expert_retirement_receipt import _observe
from firestore_server import Firestore, STAMP

SEAL_COLLECTION = "expertV2DemoRetirementSeals"
_FIELDS = ("schema", "operation", "generation", "snapshot", "successor", "ancestry", "receiptVersion")


def seal_fixture(db, operations, lease, *, generation, preflight):
    """Validate and seal in the same transaction, without altering source records."""
    from erasure_store import FirestoreErasureStore
    host = os.getenv("FIRESTORE_EMULATOR_HOST", "")
    endpoint = f"http://{host}/v1/projects/{_PROJECT}/databases/(default)/documents"
    if (not re.fullmatch(r"127\.0\.0\.1:[1-9][0-9]{0,4}", host)
            or type(db) is not Firestore or db.url != endpoint
            or type(operations) is not FirestoreErasureStore or operations._db is not db
            or operations._demo is not True
            or type(getattr(lease, "owner_uid", None)) is not str
            or not re.fullmatch(r"fixture_[a-f0-9]{32}", lease.owner_uid)):
        return "isolated_fixture_required"

    def record(tx, version):
        if type(version) is not str or not STAMP.fullmatch(version):
            return "invalid_receipt_version", []
        path = (SEAL_COLLECTION, lease.key)
        pin, = db.read(tx, (PIN_COLLECTION, lease.key), mask=list(_PIN_FIELDS))
        shared = dict(operation=lease.key, generation=generation, snapshot=preflight.snapshot,
                      successor=preflight.successor, ancestry=preflight.ancestry)
        if (pin is None or type(pin.fields.get("generation")) is not int
                or pin.fields != shared | {"writer": _WRITER_FIXTURE}):
            return "independent_fixture_pin_missing_or_changed", []
        existing, = db.read(tx, path, mask=list(_FIELDS))
        data = shared | {"schema": 1, "receiptVersion": version}
        if operations.assert_current_in_transaction(tx, lease) != generation:
            return "generation_mismatch", []
        if existing is not None:
            if (type(existing.fields.get("schema")) is int and type(existing.fields.get("generation")) is int
                    and existing.fields == data):
                return "seal_already_recorded", []
            return "seal_conflict", []
        return "synthetic_retirement_sealed", [db.write(path, data, exists=False)]

    return _observe(db, operations, lease, generation, preflight, demo_seal=record)
