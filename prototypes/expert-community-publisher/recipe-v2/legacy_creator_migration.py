"""Bounded, explicit existing-creator migration in the existing Render Preview."""
import os
import re
from time import monotonic, time

from creator_portfolio_enrollment import ALIAS, CreatorEnrollmentUnavailable, enroll_existing_public_creator
from firestore_server import Firestore
from preview_mount import PROJECT, adc_supplier

SERVICE = "srv-dcdmtdnlot8c73926ue0"
COLLECTION = "publicCreatorIndexBindings"
LIMIT = 48


def allowed(env, now):
    exact, deadline = env.get("POINTIFY_LEGACY_CREATORS_APPLY_COMMIT", ""), env.get("POINTIFY_LEGACY_CREATORS_APPLY_UNTIL", "")
    return (env.get("RENDER") == "true" and env.get("RENDER_SERVICE_ID") == SERVICE
            and env.get("GOOGLE_CLOUD_PROJECT") == PROJECT
            and not env.get("FIRESTORE_EMULATOR_HOST") and not env.get("FIREBASE_AUTH_EMULATOR_HOST")
            and re.fullmatch(r"[a-f0-9]{40}", exact) is not None
            and env.get("RENDER_GIT_COMMIT") == exact
            and re.fullmatch(r"[0-9]{10}", deadline) is not None
            and now <= int(deadline) <= now + 900)


def discover(db):
    def read(tx):
        query = {"from": [{"collectionId": COLLECTION}], "select": {"fields": [{"fieldPath": "__name__"}]},
                 "orderBy": [{"field": {"fieldPath": "__name__"}, "direction": "ASCENDING"}], "limit": LIMIT + 1}
        result = db.request("POST", ":runQuery", {"structuredQuery": query, "transaction": tx})
        if type(result) is not list or not 1 <= len(result) <= LIMIT + 2:
            raise ValueError("invalid creator migration inventory")
        aliases = []
        for index, row in enumerate(result):
            if type(row) is not dict or not row.get("readTime"):
                raise ValueError("unattested creator migration inventory")
            doc = row.get("document")
            if doc is None and index == len(result) - 1:
                continue
            name = doc.get("name", "") if type(doc) is dict else ""
            alias = name.rsplit("/", 1)[-1] if type(name) is str else ""
            if (not ALIAS.fullmatch(alias) or name != db.path((COLLECTION, alias))
                    or (aliases and alias <= aliases[-1]) or len(aliases) >= LIMIT):
                raise ValueError("unsafe or incomplete creator migration inventory")
            aliases.append(alias)
        return tuple(aliases), []
    return db.transact(read, read_only=True)


def main():
    if not allowed(os.environ, int(time())):
        return
    counts = {"linked": 0, "existing": 0, "unavailable": 0, "failed": 0}
    end = monotonic() + 65
    try:
        db = Firestore(PROJECT, oauth_token=adc_supplier())
        aliases = discover(db)
        for alias in aliases:
            if monotonic() >= end:
                counts["failed"] += len(aliases) - sum(counts.values())
                break
            try:
                phase = enroll_existing_public_creator(db, alias)
                counts[phase] += 1
            except CreatorEnrollmentUnavailable:
                counts["unavailable"] += 1
            except Exception:
                counts["failed"] += 1
        print("pointify-legacy-creators " + " ".join(f"{k}={v}" for k, v in counts.items()), flush=True)
    except Exception:
        print("pointify-legacy-creators inventory=unavailable", flush=True)


if __name__ == "__main__":
    main()
