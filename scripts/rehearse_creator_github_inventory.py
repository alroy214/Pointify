"""Authorized local read-only ADC adapter for one exact approved Preview creator."""
import argparse
import json
import os
from pathlib import Path

from firestore_server import Firestore
from plan_native_creator_inventory import OPAQUE
from prepare_creator_github_review_bundle import rehearse_current_creator, write_review_directory

PROJECT = "pointify-community-preview"
READ = frozenset({":beginTransaction", ":batchGet", ":runQuery", ":rollback"})
MAX_RESPONSE = 2_500_000


class CreatorReadOnlyPreview(Firestore):
    def __init__(self, session):
        super().__init__(PROJECT, oauth_token=lambda: None)
        self.session = session

    def request(self, method, suffix, body=None):
        if (method != "POST" or suffix not in READ
                or (suffix == ":beginTransaction" and body != {"options": {"readOnly": {}}})
                or (suffix != ":beginTransaction" and (type(body) is not dict or not body.get("transaction")))):
            raise ValueError("Rehearsal allows only exact read-only Firestore transactions")
        with self.session.post(self.url + suffix, json=body, stream=True,
                               headers={"x-goog-user-project": PROJECT},
                               timeout=(8, 40), allow_redirects=False) as response:
            if response.status_code != 200:
                raise ValueError(f"Preview read denied or unavailable (HTTP {response.status_code})")
            raw = response.raw.read(MAX_RESPONSE + 1, decode_content=True)
        if len(raw) > MAX_RESPONSE:
            raise ValueError("Preview read exceeds reviewed bound")
        return json.loads(raw)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--approved-public-alias", required=True)
    parser.add_argument("--output", type=Path, help="Optional new LOCAL directory for the private rehearsal")
    args = parser.parse_args()
    if (not OPAQUE.fullmatch(args.approved_public_alias) or os.environ.get("GOOGLE_CLOUD_PROJECT") != PROJECT
            or any(os.environ.get(flag) for flag in ("GOOGLE_APPLICATION_CREDENTIALS", "FIRESTORE_EMULATOR_HOST",
                                                     "FIREBASE_AUTH_EMULATOR_HOST"))):
        parser.error("Require one approved opaque alias and existing local ADC on exact non-emulator Preview")
    try:
        import google.auth
        from google.auth.transport.requests import AuthorizedSession
        from google.oauth2.credentials import Credentials

        adc, _ = google.auth.default(scopes=("https://www.googleapis.com/auth/datastore",))
        if not isinstance(adc, Credentials):
            raise ValueError("Existing local user ADC is required")
        with AuthorizedSession(adc) as session:
            bundle, summary = rehearse_current_creator(
                CreatorReadOnlyPreview(session), approved_alias=args.approved_public_alias,
            )
        if args.output is not None:
            write_review_directory(bundle, args.output)
    except Exception as error:
        # A status code or exception class is enough; no token, private ID, raw record or request body.
        raise SystemExit(f"Creator rehearsal unavailable ({type(error).__name__}); no Firebase or GitHub writes.") from None
    print(json.dumps(summary, sort_keys=True))


if __name__ == "__main__":
    main()
