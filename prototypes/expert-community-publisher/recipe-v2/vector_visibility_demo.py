import json
import sys
from firestore_server import Firestore
from vector_account_visibility import change_visibility

if __name__ == "__main__":
    toggle, rev = sys.argv[1:]
    db = Firestore("demo-pointify-vector", emulator=True)
    print(json.dumps(change_visibility(db, verified_uid="fake_owner_one", email_verified=True,
                                       hidden=toggle == "true", expected_revision=int(rev))))
