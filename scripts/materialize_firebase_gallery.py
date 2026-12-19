"""Materialize the existing Preview gallery with an operator-provided ADC identity."""
import argparse
from datetime import datetime, timezone
import json
import os

from firebase_gallery_projection import project_current_preview_gallery

PROJECT = "pointify-community-preview"
APPLY_GATE = "POINTIFY_PREVIEW_GALLERY_WRITE_ENABLED"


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


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--project", required=True, choices=(PROJECT,))
    parser.add_argument("--apply", action="store_true", help="Write; also requires explicit environment opt-in")
    parser.add_argument("--expert-fixture", help="One reviewed synthetic fixture JSON, read-only")
    args = parser.parse_args()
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
        result = run(args.project, apply=args.apply, env=os.environ, adc=adc_supplier, firestore=Firestore,
                     expert_fixture=fixture)
    except Exception:
        raise SystemExit("Preview gallery materialization did not complete. No credentials or records logged.") from None
    print(json.dumps(result, sort_keys=True))


if __name__ == "__main__":
    main()
