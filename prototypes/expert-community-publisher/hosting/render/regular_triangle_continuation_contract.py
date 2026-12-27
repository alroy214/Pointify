"""Inert exact Triangle continuation contract; not mounted or authorised.

No live adapter can satisfy downstream_continuation_key yet. A future separate
review must prove terminal/absence/transport evidence and the unique dispatch
binding independently. These internal evidence objects are not authentication.
No caller selector, general branch admission, sender, route, or public writer.
"""
from dataclasses import dataclass
from hashlib import sha256
import re

import regular_downstream_outcome as original
from regular_gallery_github_read import _reply

WIRE_KEY = "c69f07b8ba681bc25a55e72a9c590bdd799bc58e0403a16dc6b28801c37acf3c"
OLD_RUN = "51938104350"
SOURCE = original.TRIANGLE_SOURCE
COLLECTION = "regularGalleryTriangleContinuation"
WORKFLOW = "alroy214/Pointify/.github/workflows/community-cursor-library-event.yml@refs/heads/main"
ACTOR = "371642217"
_PHASES = frozenset(("claimed", "bound", "begun", "mutation_started", "review_claimed", "failed_final"))


def _need(condition):
    if not condition:
        raise ValueError("triangle-continuation-unavailable")


def _digest(value):
    return type(value) is str and re.fullmatch(r"[a-f0-9]{64}", value) is not None


def _claim_id():
    return sha256(("pointify-triangle-continuation-v1\n" + WIRE_KEY + "\n" + OLD_RUN).encode("ascii")).hexdigest()


def _old_fields():
    return {"schema": 1, "wireHash": WIRE_KEY, "firstRunId": original.TRIANGLE_RUN_ID,
            "firstSource": SOURCE, "runId": OLD_RUN, "source": SOURCE, "attempt": 2,
            "phase": "begun", "triangleNextSource": SOURCE}


@dataclass(frozen=True)
class AdmissionEvidence:
    """Internal evidence summary; an independently verified producer is NOT implemented."""
    wire_hash: str
    terminal_run: str
    source: str
    terminal_before_mutation: bool
    complete_public_absence: bool
    compatible_transport: bool


@dataclass(frozen=True)
class RunIdentity:
    """Only a future exact validated existing App OIDC/provenance adapter may construct this."""
    run_id: str
    source: str
    actor: str
    workflow: str
    attempt: str
    wire_hash: str
    claim_id: str


@dataclass(frozen=True)
class DispatchEvidence:
    """Unique independently attested dispatch/run binding; 200/204 alone is NOT proof."""
    identity: RunIdentity
    receipt_digest: str
    unique_binding: bool


def _identity(identity):
    _need(type(identity) is RunIdentity and original._run(identity.run_id)
          and int(identity.run_id) > int(OLD_RUN) and identity.source == SOURCE
          and identity.actor == ACTOR and identity.workflow == WORKFLOW and identity.attempt == "1"
          and identity.wire_hash == WIRE_KEY and identity.claim_id == _claim_id())
    return identity.run_id


def _base():
    return {"schema": 1, "epoch": 1, "wireHash": WIRE_KEY, "claimId": _claim_id(),
            "oldRunId": OLD_RUN, "source": SOURCE}


def _checked(row):
    _need(type(row) is dict and set(row) == set(_base()) | {"phase", "runId", "dispatchDigest"}
          and type(row["schema"]) is int and type(row["epoch"]) is int
          and all(row[k] == v for k, v in _base().items()) and row["phase"] in _PHASES)
    if row["phase"] == "claimed":
        _need(row["runId"] is None and row["dispatchDigest"] is None)
    else:
        _need(original._run(row["runId"]) and int(row["runId"]) > int(OLD_RUN)
              and _digest(row["dispatchDigest"]))
    return row


def _claim(before, evidence):
    _need(before is None and type(evidence) is AdmissionEvidence
          and evidence.wire_hash == WIRE_KEY and evidence.terminal_run == OLD_RUN
          and evidence.source == SOURCE and evidence.terminal_before_mutation is True
          and evidence.complete_public_absence is True and evidence.compatible_transport is True)
    # This consumes the sole dispatch opportunity before any network call.
    return _base() | {"phase": "claimed", "runId": None, "dispatchDigest": None}


def _bind(before, evidence):
    prior = _checked(before)
    _need(prior["phase"] == "claimed" and type(evidence) is DispatchEvidence
          and evidence.unique_binding is True and _digest(evidence.receipt_digest))
    run = _identity(evidence.identity)
    return prior | {"phase": "bound", "runId": run, "dispatchDigest": evidence.receipt_digest}


def _phase(before, identity, requested):
    prior = _checked(before)
    run = _identity(identity)
    _need(prior["runId"] == run)
    allowed = {("bound", "begun"): "begun",
               ("begun", "prewrite_failed"): "failed_final",
               ("begun", "mutation_started"): "mutation_started",
               ("mutation_started", "review_claimed"): "review_claimed"}
    pair = (prior["phase"], requested)
    # No repeated grant, repeated review, failed-after-barrier, reset, or rerun.
    _need(pair in allowed)
    return prior | {"phase": allowed[pair]}


def _cas(db, raw, change, *, enabled=False):
    """Future strictly scoped adapter only; the deployed writer cannot use this path."""
    _need(enabled is True and getattr(db, "prefix", None) == original.PREFIX
          and getattr(db, "downstream_continuation_key", None) == WIRE_KEY
          and original._key(raw) == WIRE_KEY)
    old_path = (original.COLLECTION, WIRE_KEY)
    companion_path = (COLLECTION, WIRE_KEY)

    def transaction(tx):
        exact = original._current(db, tx, raw)
        _need(original.triangle_exact_event(exact))
        old, companion = db.read(tx, old_path, companion_path, require_complete=True)
        _need(old is not None and original._row(old.fields, WIRE_KEY) == _old_fields())
        before = None if companion is None else companion.fields
        desired = _checked(change(before))
        if companion is None:
            write = db.write(companion_path, desired, exists=False)
        else:
            write = db.write(companion_path, desired, version=companion.version)
        # Never write/remove/rebind the original old durable row.
        return True, [write]

    return db.transact(transaction) is True


def claim(db, raw, evidence, *, enabled=False):
    return _cas(db, raw, lambda before: _claim(before, evidence), enabled=enabled)


def bind(db, raw, evidence, *, enabled=False):
    return _cas(db, raw, lambda before: _bind(before, evidence), enabled=enabled)


def record_phase(db, raw, identity, requested, *, enabled=False):
    return _cas(db, raw, lambda before: _phase(before, identity, requested), enabled=enabled)


def synthetic_recorded_reply(start):
    """Offline response-helper comparison only; no route or network admission."""
    return _reply(start, "200 OK", {"status": "recorded"})
