"""Unmounted exact-current downstream disposition and one owner redrive.

Dispatch acceptance is not publication. These helpers deliberately do not change
regularGalleryDelivery, render a marker, dispatch a job or grant authentication.
A future mount must authenticate the existing Gallery App OIDC run/source before
record_verified_workflow_phase; the owner mount must provide only the stable ID
returned by its authenticated exact-current finalize transaction. Ordinary recovery never reopens an accepted event without a witnessed begin.
The separately gated historical repair is pinned to one exact reviewed public
wire and consumes an absent downstream row only after external proof.
"""
from hashlib import sha256
import re

from regular_event_v2_adapter import (
    _decode, _locator, _read_current, resolve_creator_enrollment,
    _private_owner_path,
)
from regular_firestore_contract import (
    PREFIX, _delivery_path, _delivery_row, _observe_regular_visibility,
)

COLLECTION = "regularGalleryDownstreamOutcome"
PHASES = frozenset(("begun", "mutation_started", "prewrite_failed"))
_STATES = PHASES | {"redrive_claimed", "failed_final"}
# Public canonical event wire digest and the known historical terminal run.
HISTORICAL_WIRE_SHA256 = "b504782966c10bf312e3842d26d78890ef2e3fa1812a8bcc700a5d364d2dace5"
HISTORICAL_RUN_ID = "51794936778"
HISTORICAL_SOURCE = "e7515234b92b5b7b94042c6d5a48cc6f89103161"

# Separate reviewed one-shot public target from the failed Run7 begun gate.
TRIANGLE_RUN_ID = "51894449067"
TRIANGLE_SOURCE = "88999728a8735992caa3015ee1d1711ec394d8ba"
TRIANGLE_ALIAS = "ad0ba6aab6c0b3c0ce02e5294a93dab8"
TRIANGLE_STEM = "cursor-99e0396084779d69d0be7486ebe3206e0ee70dd68822a92311284b471e23b587"
TRIANGLE_PNG = "114d53b464193dbccf4353551d1449bb869e7b0dcfc844201fc3e4e1a1fbfe22"
TRIANGLE_PROFILE = "4a8de7ef03ca8a701e48ee605ff3c9f0e523bd54aa3279fb4badde17fb7cca2a"

# Exact terminal Run9, whose begun outcome was verified before any mutation grant.
DIAMOND_RUN_ID = "52130894614"
DIAMOND_SOURCE = "a787a7533f72f89e510897c6404785acc46a663a"
DIAMOND_WIRE_KEY = "dd75474bd43b03ad505acccd43c76c457e64e7d3bc03d4e3fe5957c3e0e0f906"


def _need(value):
    if not value:
        raise ValueError("regular-downstream-unavailable")


def _sha(value):
    return type(value) is str and re.fullmatch(r"[a-f0-9]{40}", value) is not None


def _run(value):
    return type(value) is str and re.fullmatch(r"[1-9][0-9]{0,19}", value) is not None


def _key(raw):
    _decode(raw)
    return sha256(b"pointify-regular-downstream-v1\n" + raw.encode("ascii")).hexdigest()


def _row(value, key):
    fields = {"schema", "wireHash", "firstRunId", "firstSource", "runId", "source", "attempt", "phase"}
    _need(type(value) is dict and set(value) in (fields, fields | {"historicalNextSource"}, fields | {"triangleNextSource"},
                                                   fields | {"diamondNextSource"})
          and type(value["schema"]) is int
          and value["schema"] == 1 and value["wireHash"] == key
          and _run(value["firstRunId"]) and _run(value["runId"])
          and _sha(value["firstSource"]) and _sha(value["source"])
          and type(value["attempt"]) is int and value["attempt"] in (1, 2)
          and value["phase"] in _STATES)
    if "historicalNextSource" in value:
        _need(_sha(value["historicalNextSource"]) and value["historicalNextSource"] != HISTORICAL_SOURCE
              and value["firstRunId"] == HISTORICAL_RUN_ID and value["firstSource"] == HISTORICAL_SOURCE
              and (value["phase"] == "redrive_claimed" if value["attempt"] == 1
                   else value["source"] == value["historicalNextSource"]))
    if "triangleNextSource" in value:
        _need(value["triangleNextSource"] == TRIANGLE_SOURCE
              and value["firstRunId"] == TRIANGLE_RUN_ID and value["firstSource"] == TRIANGLE_SOURCE
              and (value["phase"] == "redrive_claimed" if value["attempt"] == 1
                   else value["source"] == value["triangleNextSource"]))
    if "diamondNextSource" in value:
        _need(key == DIAMOND_WIRE_KEY and _sha(value["diamondNextSource"])
              and value["diamondNextSource"] != DIAMOND_SOURCE
              and value["firstRunId"] == DIAMOND_RUN_ID and value["firstSource"] == DIAMOND_SOURCE
              and (value["phase"] == "redrive_claimed" if value["attempt"] == 1
                   else value["source"] == value["diamondNextSource"]))
    if value["attempt"] == 1:
        _need(value["runId"] == value["firstRunId"] and value["source"] == value["firstSource"]
              and value["phase"] != "failed_final")
    else:
        _need(int(value["runId"]) > int(value["firstRunId"])
              and value["phase"] not in ("prewrite_failed", "redrive_claimed"))
    return value


def transition(before, key, source, run_id, phase):
    """Pure monotone single-run disposition; no failure after mutation barrier."""
    _need(_sha(source) and _run(run_id) and phase in PHASES)
    if before is None:
        _need(phase == "begun")
        return {"schema": 1, "wireHash": key, "firstRunId": run_id,
                "firstSource": source, "runId": run_id, "source": source,
                "attempt": 1, "phase": phase}
    prior = _row(before, key)
    if prior["phase"] == "redrive_claimed":
        _need(phase == "begun" and int(run_id) > int(prior["runId"])
              and all(field not in prior or source == prior[field]
                      for field in ("historicalNextSource", "triangleNextSource", "diamondNextSource")))
        return prior | {"runId": run_id, "source": source, "attempt": 2, "phase": "begun"}
    _need(prior["runId"] == run_id and prior["source"] == source)
    if prior["phase"] == phase:
        # A lost mutation grant is ambiguous. Never acknowledge it twice.
        _need(phase != "mutation_started")
        return prior
    _need(prior["phase"] == "begun" and phase in ("mutation_started", "prewrite_failed"))
    if phase == "prewrite_failed" and prior["attempt"] == 2:
        phase = "failed_final"
    return prior | {"phase": phase}


def claim(before, key):
    """One irreversible claim before any network, never rewrite dispatch state."""
    _need(before is not None)
    prior = _row(before, key)
    _need(prior["attempt"] == 1 and prior["phase"] == "prewrite_failed")
    return prior | {"phase": "redrive_claimed"}


def _current(db, tx, raw, expected_stable=None):
    _need(getattr(db, "prefix", None) == PREFIX)
    locator, envelope = _decode(raw)
    scope = resolve_creator_enrollment(db, tx, locator.creator_alias)
    owner, = db.read(tx, _private_owner_path(scope.uid, scope.generation), require_complete=True)
    _need(scope.alias == locator.creator_alias and owner is not None
          and owner.fields.get("alias") == scope.alias)
    matches = [slot for slot in range(1, 11) if _locator(scope, slot) == locator]
    _need(len(matches) == 1)
    slot = matches[0]
    result = _read_current(db, tx, scope, slot, expected_stable=expected_stable)
    _need(result.locator == locator and result.envelope == envelope
          and result.dispatch_inputs()["event"] == raw)
    observed, _, source_version = _observe_regular_visibility(db, tx, scope.uid, slot)
    stable = observed.get("stableId")
    _need(observed.get("visibility") == "current" and
          (expected_stable is None or expected_stable == stable))
    row, = db.read(tx, _delivery_path(stable), require_complete=True)
    delivery = _delivery_row(row, stable)
    _need(delivery is not None and delivery["state"] == "accepted"
          and delivery["visibility"] == "current" and delivery["sourceVersion"] == source_version
          and delivery["revision"] == envelope.revision)
    return result


def record_verified_workflow_phase(db, raw, source, run_id, phase):
    """Trusted internal seam ONLY after existing exact OIDC run/source admission.

    The workflow must acknowledge begun before doing any mutation, then
    acknowledge mutation_started BEFORE its first possible external write.
    Never claim prewrite_failed after that barrier, even if the write failed.
    """
    key = _key(raw)
    path = (COLLECTION, key)
    def write(tx):
        _current(db, tx, raw)
        row, = db.read(tx, path, require_complete=True)
        before = None if row is None else row.fields
        desired = transition(before, key, source, run_id, phase)
        if desired == before:
            return True, []
        change = db.write(path, desired, exists=False) if row is None else db.write(path, desired, version=row.version)
        return True, [change]
    return db.transact(write)


def verify_prewrite_failure_grant(db, raw, source, run_id):
    """Read-only eligibility before scoped absence proof; never grants mutation."""
    key = _key(raw)
    def read(tx):
        _current(db, tx, raw)
        row, = db.read(tx, (COLLECTION, key), require_complete=True)
        _need(row is not None)
        prior = _row(row.fields, key)
        _need(prior["source"] == source and prior["runId"] == run_id
              and prior["phase"] in ("begun", "prewrite_failed"))
        return True, []
    return db.transact(read, read_only=True)


def diamond_exact_wire(raw):
    return _key(raw) == DIAMOND_WIRE_KEY


def _diamond_current_begun(db, tx, stable, raw):
    key = _key(raw)
    _need(diamond_exact_wire(raw))
    event = _current(db, tx, raw, expected_stable=stable)
    row, = db.read(tx, (COLLECTION, key), require_complete=True)
    _need(row is not None)
    prior = _row(row.fields, key)
    _need(prior == {"schema": 1, "wireHash": key, "firstRunId": DIAMOND_RUN_ID,
                   "firstSource": DIAMOND_SOURCE, "runId": DIAMOND_RUN_ID,
                   "source": DIAMOND_SOURCE, "attempt": 1, "phase": "begun"})
    return event, row, prior


def verify_diamond_owner_preclaim(db, stable, raw):
    """Same exact current/begun predicates as the writer, with no mutation."""
    _need(type(stable) is str and re.fullmatch(r"[a-f0-9]{64}", stable) is not None)
    def read(tx):
        _diamond_current_begun(db, tx, stable, raw)
        return True, []
    return db.transact(read, read_only=True)


def claim_verified_diamond_owner_redrive(db, stable, raw, approved_source):
    """One exact existing begun-row claim, only after verified terminal Run9 absence."""
    _need(type(stable) is str
          and re.fullmatch(r"[a-f0-9]{64}", stable) is not None
          and _sha(approved_source) and approved_source != DIAMOND_SOURCE
          and diamond_exact_wire(raw))
    key = _key(raw)
    path = (COLLECTION, key)
    def write(tx):
        event, row, prior = _diamond_current_begun(db, tx, stable, raw)
        consumed = prior | {"phase": "redrive_claimed", "diamondNextSource": approved_source}
        _row(consumed, key)
        return event, [db.write(path, consumed, version=row.version)]
    return db.transact(write)


def claim_verified_owner_redrive(db, stable, raw):
    """Trusted internal seam ONLY after exact authenticated owner finalize.

    Atomically consume a matching one-use claim. The caller may dispatch the
    returned exact event only once, after an independent fresh current proof.
    Any ambiguous dispatch failure remains consumed. Existing accepted delivery,
    source, stable binding and canonical artifacts are never changed by this.
    """
    _need(type(stable) is str and re.fullmatch(r"[a-f0-9]{64}", stable) is not None)
    key = _key(raw)
    path = (COLLECTION, key)
    def write(tx):
        event = _current(db, tx, raw, expected_stable=stable)
        row, = db.read(tx, path, require_complete=True)
        _need(row is not None)
        consumed = claim(row.fields, key)
        return event, [db.write(path, consumed, version=row.version)]
    return db.transact(write)

def claim_verified_historical_owner_redrive(db, stable, raw, approved_source):
    """Only the exact reviewed historical event after verified public absence.

    The mounted owner caller must prove the known terminal run, exact source
    and fresh GitHub target absence before reaching this transaction. No
    outcome row may exist; no existing state (even failed) can be reset.
    """
    _need(type(stable) is str and re.fullmatch(r"[a-f0-9]{64}", stable) is not None)
    _need(_sha(approved_source) and approved_source != HISTORICAL_SOURCE
          and type(raw) is str and raw.isascii()
          and sha256(raw.encode("ascii")).hexdigest() == HISTORICAL_WIRE_SHA256)
    key = _key(raw)
    path = (COLLECTION, key)
    def write(tx):
        event = _current(db, tx, raw, expected_stable=stable)
        row, = db.read(tx, path, require_complete=True)
        _need(row is None)
        consumed = {"schema": 1, "wireHash": key, "firstRunId": HISTORICAL_RUN_ID,
                    "firstSource": HISTORICAL_SOURCE, "runId": HISTORICAL_RUN_ID,
                    "source": HISTORICAL_SOURCE, "attempt": 1, "phase": "redrive_claimed",
                    "historicalNextSource": approved_source}
        _row(consumed, key)
        return event, [db.write(path, consumed, exists=False)]
    return db.transact(write)


def triangle_exact_event(event):
    """Verified public source target; no client selector or private identity is accepted."""
    try:
        meta = event.metadata
        envelope = event.envelope
        return (type(meta) is dict and meta.get("stem") == TRIANGLE_STEM
                and meta.get("creatorAlias") == TRIANGLE_ALIAS
                and meta.get("namePolicy") == "regular-color-shape-v1"
                and envelope.kind == "regular" and envelope.visibility == "current" and envelope.revision == 1
                and type(event.png) is bytes and type(event.profile) is bytes
                and sha256(event.png).hexdigest() == TRIANGLE_PNG
                and sha256(event.profile).hexdigest() == TRIANGLE_PROFILE)
    except (AttributeError, TypeError):
        return False


def claim_verified_triangle_owner_redrive(db, stable, raw, approved_source):
    """One absent-outcome claim for only the independently reviewed exact Run7 target.

    Call only after existing owner authentication/current source and exact terminal
    bot-run public absence preflight. Atomic current reproof and absent CAS remain
    mandatory; no ordinary absence or historical Ring pin is reused.
    """
    _need(type(stable) is str and re.fullmatch(r"[a-f0-9]{64}", stable) is not None
          and approved_source == TRIANGLE_SOURCE)
    key = _key(raw)
    path = (COLLECTION, key)
    def write(tx):
        event = _current(db, tx, raw, expected_stable=stable)
        _need(triangle_exact_event(event))
        row, = db.read(tx, path, require_complete=True)
        _need(row is None)
        consumed = {"schema": 1, "wireHash": key, "firstRunId": TRIANGLE_RUN_ID,
                    "firstSource": TRIANGLE_SOURCE, "runId": TRIANGLE_RUN_ID,
                    "source": TRIANGLE_SOURCE, "attempt": 1, "phase": "redrive_claimed",
                    "triangleNextSource": TRIANGLE_SOURCE}
        _row(consumed, key)
        return event, [db.write(path, consumed, exists=False)]
    return db.transact(write)


def verify_review_mutation_grant(db, raw, source, run_id):
    """Historical/present phased rows may review only after their exact grant.

    Existing unphased (non-historical) writers remain compatible during the
    backend-first transition, but absence must be a complete attested read.
    """
    _need(_sha(source) and _run(run_id))
    key = _key(raw)
    def read(tx):
        row, = db.read(tx, (COLLECTION, key), require_complete=True)
        if row is None:
            _need(sha256(raw.encode("ascii")).hexdigest() != HISTORICAL_WIRE_SHA256
                  and run_id != TRIANGLE_RUN_ID and key != DIAMOND_WIRE_KEY)
            return True, []
        _current(db, tx, raw)
        prior = _row(row.fields, key)
        _need(prior["source"] == source and prior["runId"] == run_id
              and prior["phase"] == "mutation_started")
        return True, []
    return db.transact(read, read_only=True)
