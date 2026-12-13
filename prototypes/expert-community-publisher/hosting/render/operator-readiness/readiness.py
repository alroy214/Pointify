"""Explicit operator runtime diagnostic; no route, writes, or Identity Toolkit access."""
import argparse
from dataclasses import asdict
import json
import os
from pathlib import Path
import re
import sys
from time import time
from urllib.error import URLError

PROJECT = "pointify-community-preview"
_SERVICE = re.compile(r"srv-[a-z0-9]{16,64}")
_SHA = re.compile(r"[a-f0-9]{40}")
_ROOT = Path(__file__).resolve()
_OPS = frozenset((":beginTransaction", ":runQuery", ":batchGet", ":rollback"))


def allowed(env, service, commit, start, end, now):
    return (type(service) is str and _SERVICE.fullmatch(service) is not None
            and type(commit) is str and _SHA.fullmatch(commit) is not None
            and env.get("RENDER") == "true"
            and env.get("RENDER_SERVICE_ID") == service and env.get("RENDER_GIT_COMMIT") == commit
            and env.get("GOOGLE_CLOUD_PROJECT") == PROJECT
            and not env.get("FIRESTORE_EMULATOR_HOST") and not env.get("FIREBASE_AUTH_EMULATOR_HOST")
            and type(start) is int and type(end) is int and 0 < start < end <= start + 300
            and start <= now < end)


def _op_allowed(method, suffix, body):
    if method != "POST" or suffix not in _OPS or type(body) is not dict:
        return False
    if suffix == ":beginTransaction":
        return body == {"options": {"readOnly": {}}}
    return type(body.get("transaction")) is str and bool(body["transaction"])


def _claim_instance(stage, commit):
    # Local ephemeral lock only. No server state or writes to protected project.
    path = stage / ("operator-readiness-" + commit + ".seen")
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
    os.close(fd)


_REMOTE_CODES = {
    "PERMISSION_DENIED": "permission_denied",
    "UNAUTHENTICATED": "unauthenticated",
    "DEADLINE_EXCEEDED": "timeout",
    "ABORTED": "aborted",
    "RESOURCE_EXHAUSTED": "resource_exhausted",
    "FAILED_PRECONDITION": "failed_precondition",
    "INVALID_ARGUMENT": "invalid_request",
    "UNAVAILABLE": "unavailable",
}


def _failure(phase, reason):
    return {"status": "incomplete_inventory", "phase": phase, "reason": reason}


def _category(error, firestore_error=None):
    if firestore_error is not None and isinstance(error, firestore_error):
        return _REMOTE_CODES.get(error.code, "other")
    if isinstance(error, TimeoutError) or (
            isinstance(error, URLError) and isinstance(error.reason, TimeoutError)):
        return "timeout"
    if isinstance(error, PermissionError):
        return "permission_denied"
    if isinstance(error, (ValueError, TypeError, KeyError)):
        return "invalid_response"
    if isinstance(error, OSError):
        return "io_error"
    return "other"


def _phase(suffix, body):
    if suffix == ":runQuery":
        sources = body.get("structuredQuery", {}).get("from", [])
        return "media_list" if sources == [{"collectionId": "expertV2PublicMedia"}] else "ancestry_read"
    return {":beginTransaction": "transaction_begin", ":batchGet": "ancestry_read",
            ":rollback": "rollback"}.get(suffix, "read_guard")


def observe(service, commit, start, end):
    if not allowed(os.environ, service, commit, start, end, time()):
        return {"status": "disabled"}
    stage = _ROOT.parents[5] / ".pointify-render-worker"
    try:
        _claim_instance(stage, commit)
    except FileExistsError:
        return {"status": "already_attempted_in_instance"}
    except OSError as exc:
        return _failure("local_lock", _category(exc))

    active_phase = "module_load"
    identified = None
    firestore_error = None
    last_ancestry_or_list = None

    def note_incomplete(reason):
        nonlocal identified
        if reason in ("inventory_validation", "inventory_limit"):
            identified = _failure(reason, "bounded_refusal")
        elif identified is None:
            identified = _failure(last_ancestry_or_list or active_phase, "invalid_response")

    try:
        sys.path[:0] = [str(stage), str(_ROOT.parent)]
        from expert_attribution_operator_audit import _bounded_inventory
        from firestore_server import Firestore, FirestoreError
        from preview_mount import adc_supplier
        firestore_error = FirestoreError
        active_phase = "adc_init"
        credential = adc_supplier()

        class ReadOnlyPreviewFirestore(Firestore):
            def request(self, method, suffix, body=None):
                nonlocal active_phase, identified, last_ancestry_or_list
                if not _op_allowed(method, suffix, body):
                    identified = _failure("read_guard", "invalid_request")
                    raise PermissionError("read-only operator")
                active_phase = _phase(suffix, body)
                if active_phase in ("media_list", "ancestry_read"):
                    last_ancestry_or_list = active_phase
                if not allowed(os.environ, service, commit, start, end, time()) and suffix != ":rollback":
                    identified = _failure("deadline", "timeout")
                    raise PermissionError("operator window closed")
                # A retry after Firestore ABORTED should describe its own result.
                if active_phase == "transaction_begin":
                    identified = None
                    last_ancestry_or_list = None
                try:
                    return super().request(method, suffix, body)
                except Exception as exc:
                    if identified is None:
                        identified = _failure(active_phase, _category(exc, firestore_error))
                    raise

        report = _bounded_inventory(
            ReadOnlyPreviewFirestore(PROJECT, oauth_token=credential), "complete_preview_inventory",
            note_incomplete=note_incomplete,
        )
        if not allowed(os.environ, service, commit, start, end, time()):
            return _failure("deadline", "timeout")
        return (asdict(report) if report.status == "complete_preview_inventory"
                else identified or _failure("inventory_validation", "bounded_refusal"))
    except Exception as exc:
        return identified or _failure(active_phase, _category(exc, firestore_error))


def main():
    p = argparse.ArgumentParser()
    p.add_argument("service")
    p.add_argument("commit")
    p.add_argument("start", type=int)
    p.add_argument("end", type=int)
    a = p.parse_args()
    print("pointify_preview_readiness " + json.dumps(
        observe(a.service, a.commit, a.start, a.end), sort_keys=True, separators=(",", ":")), flush=True)


if __name__ == "__main__":
    main()
