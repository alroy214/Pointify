"""One explicitly scoped Preview generation enrollment; metadata only, review by default."""
import argparse
from getpass import getpass
import os
from pathlib import Path
import re
import sys

PROJECT = "pointify-community-preview"
UID = re.compile(r"[A-Za-z0-9_-]{1,128}")
sys.path.insert(0, str(Path(__file__).resolve().parent.parent))


class PreviewGenerationDB:
    def __init__(self):
        from firestore_server import Firestore
        from preview_mount import adc_supplier
        self.client = Firestore(PROJECT, oauth_token=adc_supplier())

    def path(self, path):
        return self.client.path(tuple(path.split("/")))

    def request(self, operation, body):
        return self.client.request("POST", ":" + operation, body)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apply", action="store_true", help="Create missing generation only")
    args = parser.parse_args()
    if (os.getenv("GOOGLE_CLOUD_PROJECT") != PROJECT
            or os.getenv("POINTIFY_PREVIEW_GENERATION_OPERATOR") != PROJECT
            or os.getenv("FIREBASE_AUTH_EMULATOR_HOST")
            or os.getenv("FIRESTORE_EMULATOR_HOST")
            or not sys.stdin.isatty()):
        raise SystemExit("Operator scope unavailable")
    uid = getpass("Authorized Preview account UID: ").strip()
    if UID.fullmatch(uid) is None:
        raise SystemExit("Operator scope unavailable")
    if args.apply and input("Type CREATE to authorize this exact account: ") != "CREATE":
        raise SystemExit("Operator scope unavailable")
    try:
        import firebase_admin
        from firebase_admin import auth, credentials
        from generation_enrollment import provision
        app = firebase_admin.initialize_app(credentials.ApplicationDefault(),
            {"projectId": PROJECT}, name="pointify-preview-generation-operator")
        user = auth.get_user(uid, app=app)
        created = user.user_metadata.creation_timestamp
        if (app.project_id != PROJECT or user.uid != uid or user.disabled is not False
                or user.email_verified is not True or getattr(user, "tenant_id", None)
                or type(created) is not int or not 0 < created < (1 << 63)):
            raise ValueError("Unverified Preview account")
        result = provision(PreviewGenerationDB(), uid, created, apply=args.apply)
    except Exception:
        raise SystemExit("Generation enrollment unavailable; no account details emitted") from None
    if result not in ("missing", "already-present", "created"):
        raise SystemExit("Unexpected generation status")
    print(result)


if __name__ == "__main__":
    main()
