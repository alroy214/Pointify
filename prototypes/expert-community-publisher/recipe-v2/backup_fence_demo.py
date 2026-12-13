"""Run the real #159 fence admission only for known synthetic local identities."""
import sys

from account_erasure import VerifiedIdentity, PREVIEW
from erasure_identity import VerifiedErasureAuthentication
from erasure_store import FirestoreErasureStore, _DEMO_PROJECT
from firestore_server import Firestore

FIXTURES = {"fake_fence_owner", "fake_fence_empty"}
NOW = 1_799_999_999

if __name__ == "__main__":
    uid, = sys.argv[1:]
    if uid not in FIXTURES:
        raise SystemExit("unexpected synthetic identity")
    db = Firestore(_DEMO_PROJECT, emulator=True)
    adapter = FirestoreErasureStore(db, demo=True, clock=lambda: NOW)
    signed = VerifiedErasureAuthentication(
        VerifiedIdentity(uid, PREVIEW, True, NOW - 2), (NOW - 200) * 1000,
    )
    adapter.start_verified(signed, confirm=True)
