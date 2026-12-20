"""Materialize the existing Preview gallery with an operator-provided ADC identity."""
import argparse
from datetime import datetime, timezone
from hashlib import sha256
import hmac
import json
import os

from firebase_gallery_projection import project_current_preview_gallery

PROJECT = "pointify-community-preview"
APPLY_GATE = "POINTIFY_PREVIEW_GALLERY_WRITE_ENABLED"
EXPERT_APPLY_GATE = "POINTIFY_PREVIEW_EXPERT_ONE_FIXTURE_WRITE"
INVENTORY_APPLY_GATE = "POINTIFY_PREVIEW_EXPERT_IMAGE_INVENTORY_WRITE"


def run(project, *, apply, env, adc, firestore, expert_fixture=None):
    if (project != PROJECT or env.get("GOOGLE_CLOUD_PROJECT") != PROJECT
            or any(env.get(key) for key in ("FIRESTORE_EMULATOR_HOST", "FIREBASE_AUTH_EMULATOR_HOST"))):
        raise ValueError("Exact non-emulator Preview context required")
    if apply and env.get(APPLY_GATE) != "1":
        raise ValueError("Explicit Preview writer opt-in required")

    if expert_fixture is not None:
        if apply:
            raise ValueError("No independently approved Preview asset writer; fixture dry-run only")
        from firebase_gallery_expert_fixture_writer import ExpertFixturePermit, reconcile_expert_fixture
        ExpertFixturePermit.parse(expert_fixture)
        db = firestore(PROJECT, oauth_token=adc())
        return reconcile_expert_fixture(db, expert_fixture, apply=False)

    db = firestore(PROJECT, oauth_token=adc())
    cutoff = datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")
    result = project_current_preview_gallery(db, cutoff=cutoff, apply=apply)
    return {key: result[key] for key in ("candidates", "retired", "applied", "writes") if key in result}


def run_expert_operator(project, raw, fixture, reviewed_hash, env, *, bootstrap=False, append=False, backfill_legacy=False):
    if (project != PROJECT or env.get("GOOGLE_CLOUD_PROJECT") != PROJECT
            or any(env.get(key) for key in ("FIRESTORE_EMULATOR_HOST", "FIREBASE_AUTH_EMULATOR_HOST",
                                            "GOOGLE_APPLICATION_CREDENTIALS"))):
        raise ValueError("Local operator ADC with exact non-emulator Preview project required")
    apply = reviewed_hash is not None
    if apply and (env.get(EXPERT_APPLY_GATE) != "1"
                  or not hmac.compare_digest(sha256(raw).hexdigest(), reviewed_hash)):
        raise ValueError("Exact independently reviewed fixture digest and explicit operator apply required")

    import google.auth
    from google.auth.transport.requests import Request
    from google.oauth2.credentials import Credentials
    from firebase_gallery_expert_fixture_writer import ExpertFixturePermit, activate_expert_fixture
    from firestore_server import Firestore

    ExpertFixturePermit.parse(fixture)
    credentials, _ = google.auth.default(scopes=("https://www.googleapis.com/auth/datastore",))
    if not isinstance(credentials, Credentials):
        raise ValueError("Existing user ADC authorization required")

    def obtain():
        if not credentials.valid:
            credentials.refresh(Request())
        return credentials.token

    database = Firestore(PROJECT, oauth_token=obtain, preview_operator_quota=True)
    return activate_expert_fixture(database, fixture, apply=apply, bootstrap=bootstrap, append=append,
                                   backfill_legacy=backfill_legacy)


def run_images(project, *, apply, env, adc, firestore):
    if (project != PROJECT or env.get("GOOGLE_CLOUD_PROJECT") != PROJECT
            or any(env.get(key) for key in ("FIRESTORE_EMULATOR_HOST", "FIREBASE_AUTH_EMULATOR_HOST",
                                            "GOOGLE_APPLICATION_CREDENTIALS"))):
        raise ValueError("Exact non-emulator Preview ADC context required")
    if apply and env.get(INVENTORY_APPLY_GATE) != "1":
        raise ValueError("Explicit authorized Expert inventory writer is required")
    from firebase_gallery_expert_image_reconcile import reconcile_preview_expert_images
    db = firestore(PROJECT, oauth_token=adc(), preview_operator_quota=True)
    cutoff = datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")
    return reconcile_preview_expert_images(db, cutoff=cutoff, apply=apply)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--project", required=True, choices=(PROJECT,))
    parser.add_argument("--apply", action="store_true", help="Write; also requires explicit environment opt-in")
    parser.add_argument("--expert-fixture", help="One reviewed synthetic fixture JSON; dry-run by default")
    parser.add_argument("--apply-expert-fixture", metavar="REVIEWED_RECEIPT_SHA256",
                        help="Activate only the exact reviewed Expert receipt")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--append-expert-fixture", action="store_true",
                      help="Append one reviewed already-public item to the exact synthetic window")
    mode.add_argument("--bootstrap-expert-fixture", action="store_true",
                        help="Require absent index and write only the first exact fixture on apply")
    parser.add_argument("--backfill-legacy-expert-published-at", action="store_true",
                        help="Allow canonical creation-time repair only for an attested new-fixture receipt")
    parser.add_argument("--reconcile-expert-images", action="store_true",
                        help="Reconcile the complete bounded static Expert inventory; dry-run by default")
    args = parser.parse_args()
    if args.reconcile_expert_images and (args.expert_fixture is not None or args.bootstrap_expert_fixture
                                         or args.append_expert_fixture or args.apply_expert_fixture is not None
                                         or args.backfill_legacy_expert_published_at):
        parser.error("Expert inventory reconciliation cannot run with fixture operation flags")
    if args.backfill_legacy_expert_published_at and not (args.bootstrap_expert_fixture or args.append_expert_fixture):
        parser.error("Legacy repair requires --bootstrap-expert-fixture or --append-expert-fixture")
    if (args.apply_expert_fixture is not None or args.bootstrap_expert_fixture or args.append_expert_fixture) and (
            args.expert_fixture is None or args.apply
    ):
        parser.error("Expert bootstrap/apply require --expert-fixture and cannot be combined with --apply")
    try:
        from preview_mount import adc_supplier
        from firestore_server import Firestore
        fixture = None
        if args.expert_fixture is not None:
            with open(args.expert_fixture, "rb") as handle:
                raw = handle.read(2049)
            if len(raw) > 2048:
                raise ValueError("Fixture receipt exceeds limit")
            fixture = json.loads(raw)
            if fixture is None:
                raise ValueError("A JSON null must not select the other materializer")
        if args.reconcile_expert_images:
            result = run_images(args.project, apply=args.apply, env=os.environ, adc=adc_supplier, firestore=Firestore)
        elif args.expert_fixture is not None and not args.apply:
            result = run_expert_operator(args.project, raw, fixture, args.apply_expert_fixture, os.environ,
                                         bootstrap=args.bootstrap_expert_fixture, append=args.append_expert_fixture,
                                         backfill_legacy=args.backfill_legacy_expert_published_at)
        else:
            result = run(args.project, apply=args.apply, env=os.environ, adc=adc_supplier, firestore=Firestore,
                         expert_fixture=fixture)
    except Exception:
        raise SystemExit("Preview gallery materialization did not complete. No credentials or records logged.") from None
    print(json.dumps(result, sort_keys=True))


if __name__ == "__main__":
    main()
