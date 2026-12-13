"""Explicit operator runtime diagnostic; no route, writes, or Identity Toolkit access."""
import argparse
from dataclasses import asdict
import json
import os
from pathlib import Path
import re
import sys
from time import time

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


def observe(service, commit, start, end):
    if not allowed(os.environ, service, commit, start, end, time()):
        return {"status": "disabled"}
    stage = _ROOT.parents[5] / ".pointify-render-worker"
    try:
        _claim_instance(stage, commit)
    except FileExistsError:
        return {"status": "already_attempted_in_instance"}
    except OSError:
        return {"status": "incomplete_inventory"}
    try:
        sys.path[:0] = [str(stage), str(_ROOT.parent)]
        from expert_attribution_operator_audit import _bounded_inventory
        from firestore_server import Firestore
        from preview_mount import adc_supplier

        class ReadOnlyPreviewFirestore(Firestore):
            def request(self, method, suffix, body=None):
                if not _op_allowed(method, suffix, body):
                    raise PermissionError("read-only operator")
                if not allowed(os.environ, service, commit, start, end, time()) and suffix != ":rollback":
                    raise PermissionError("operator window closed")
                return super().request(method, suffix, body)

        report = _bounded_inventory(
            ReadOnlyPreviewFirestore(PROJECT, oauth_token=adc_supplier()), "complete_preview_inventory"
        )
        if not allowed(os.environ, service, commit, start, end, time()):
            return {"status": "incomplete_inventory"}
        return asdict(report) if report.status == "complete_preview_inventory" else {"status": "incomplete_inventory"}
    except Exception:
        return {"status": "incomplete_inventory"}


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
