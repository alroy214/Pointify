"""Inert, exact Triangle outcome observation only; no route, sender or writer.

The observer can never accept a caller-provided locator, source, run or slot.
A future mount would require separate approval and an exact protected observer
run. The terminal failed Run8 is not a credential or an observer run.
"""
from time import monotonic

import regular_downstream_outcome as outcome
from firestore_server import gallery_deadline_scope
from gallery_event_review_receiver import _claims, EVENT_WRITER_AUDIENCE
from regular_event_v2_adapter import resolve_creator_enrollment, _read_current
from regular_gallery_github_read import _verify

_TRIANGLE_SLOT = 3
_TRIANGLE_RETRY_RUN = "51938104350"
_PHASES = frozenset(("begun", "mutation_started", "failed_final"))
_READ_SECONDS = 40


def _read_exact_triangle_outcome(db):
    """Internal seam; derive the current wire and verify only the exhausted row."""
    outcome._need(getattr(db, "prefix", None) == outcome.PREFIX)

    def read(tx):
        scope = resolve_creator_enrollment(db, tx, outcome.TRIANGLE_ALIAS)
        outcome._need(scope.alias == outcome.TRIANGLE_ALIAS)
        event = _read_current(db, tx, scope, _TRIANGLE_SLOT)
        outcome._need(outcome.triangle_exact_event(event))
        raw = event.dispatch_inputs()["event"]
        exact = outcome._current(db, tx, raw)
        outcome._need(outcome.triangle_exact_event(exact))
        key = outcome._key(raw)
        row, = db.read(tx, (outcome.COLLECTION, key), require_complete=True)
        outcome._need(row is not None)
        prior = outcome._row(row.fields, key)
        phase = prior["phase"]
        outcome._need(phase in _PHASES and prior == {
            "schema": 1, "wireHash": key,
            "firstRunId": outcome.TRIANGLE_RUN_ID, "firstSource": outcome.TRIANGLE_SOURCE,
            "runId": _TRIANGLE_RETRY_RUN, "source": outcome.TRIANGLE_SOURCE,
            "attempt": 2, "phase": phase, "triangleNextSource": outcome.TRIANGLE_SOURCE,
        })
        return phase, []

    with gallery_deadline_scope(monotonic() + _READ_SECONDS):
        phase = db.transact(read, read_only=True)
    outcome._need(phase in _PHASES)
    return phase


def make_triangle_outcome_observer(db_factory, jwks, *, enabled=False,
                                   approved_observer_run=None):
    """Unmounted factory for existing exact App OIDC; no observer by default."""
    if (enabled is not True or not callable(db_factory)
            or not outcome._run(approved_observer_run)
            or int(approved_observer_run) <= int(_TRIANGLE_RETRY_RUN)):
        return None
    claims = _claims({"source": outcome.TRIANGLE_SOURCE,
                      "runId": approved_observer_run})

    def observe(authorization):
        try:
            if _verify(authorization, jwks, audience=EVENT_WRITER_AUDIENCE,
                       required=claims, allow_github_x5t=True) is not True:
                return {"status": "unavailable", "proof": False}
            phase = _read_exact_triangle_outcome(db_factory())
        except Exception:
            return {"status": "unavailable", "proof": False}
        return {"status": phase, "proof": True}

    return observe
