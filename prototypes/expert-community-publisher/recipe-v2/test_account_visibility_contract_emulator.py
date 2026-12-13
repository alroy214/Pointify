"""End-to-end persistence/read contract, not a mounted account API."""
from hashlib import sha256
from io import BytesIO
import json
import os
import unittest
from uuid import uuid4

from firestore_server import Firestore
from publication_gateway import BASE, make_publication_wsgi
from vector_account_visibility import change_visibility, VisibilityUnavailable

_DEMO = "demo-pointify-visibility"
_IMAGE = bytes.fromhex("89504e470d0a1a0a")


class GatewayStore:
    """Adapt the real local REST transport to #152's existing gateway interface."""
    def __init__(self, db):
        self.db = db

    def path(self, path):
        return self.db.path(tuple(path.split("/")))

    def request(self, operation, body):
        return self.db.request("POST", ":" + operation, body)


@unittest.skipUnless(os.environ.get("FIRESTORE_EMULATOR_HOST"), "requires a disposable demo emulator")
class AccountVisibilityContractEmulatorTest(unittest.TestCase):
    def setUp(self):
        self.db = Firestore(_DEMO, emulator=True)
        self.a, self.b = "owner_a_" + uuid4().hex, "owner_b_" + uuid4().hex
        self.a_id, self.b_id, self.old_id = [sha256(uuid4().bytes).hexdigest() for _ in range(3)]
        credential_calls = []
        self.verify_calls = credential_calls
        def local_only(_token):
            credential_calls.append(True)
            return {"uid": self.a, "email_verified": True}
        self.wsgi = make_publication_wsgi(GatewayStore(self.db), local_only)
        self.put(("config", "community"), enabled=True, publicReadEnabled=True, writesEnabled=True)
        self.put(("config", "expertRecipeQueue"), enabled=True, requireAttributedPublicMedia=True)
        self.seed_media(self.a_id, self.a)
        self.seed_media(self.b_id, self.b)
        self.put(("expertV2PublicFeed", "recent"), ids=[self.a_id, self.b_id])
        self.design = ("designs", self.a + "_1")
        self.other = ("designs", self.b + "_1")
        self.put(self.design, ownerUid=self.a, slot="1", status="published")
        self.put(self.other, ownerUid=self.b, slot="1", status="published")
        self.backup = ("pointifyPrivateBackups", self.a, "snapshots", "current")
        self.put(self.backup, fixture=True)

    def put(self, path, **fields):
        self.db.request("POST", ":commit", {"writes": [self.db.write(path, fields)]})

    def read(self, path):
        def read_in_tx(tx):
            row, = self.db.read(tx, path)
            return row.fields if row else None, []
        return self.db.transact(read_in_tx, read_only=True)

    def seed_media(self, key, owner=None):
        fields = dict(status="published", payload=_IMAGE, mime="image/png",
                      sha256=sha256(_IMAGE).hexdigest(), hotspotX=.25, hotspotY=.5)
        if owner:
            fields["ownerKey"] = sha256(owner.encode()).hexdigest()
        self.put(("expertV2PublicMedia", key), **fields)

    def visible(self, hidden, version, *, uid=None, verified=True):
        return change_visibility(self.db, verified_uid=uid or self.a, email_verified=verified,
                                 hidden=hidden, expected_revision=version)

    def http(self, path, method="GET"):
        outcomes = []
        content = b"".join(self.wsgi({
            "PATH_INFO": path, "REQUEST_METHOD": method, "CONTENT_LENGTH": "0",
            "HTTP_AUTHORIZATION": "", "wsgi.input": BytesIO(),
        }, lambda status, headers: outcomes.append((int(status.split()[0]), dict(headers)))))
        status, headers = outcomes[0]
        self.assertEqual(headers["Cache-Control"], "no-store")
        return status, content

    def feed(self):
        status, raw = self.http(BASE + "catalog")
        self.assertEqual(status, 200)
        return [item["id"] for item in json.loads(raw)["items"]]

    def test_single_trusted_commit_controls_vector_and_attributed_expert_then_restores(self):
        self.assertEqual(self.feed(), [self.a_id, self.b_id])
        self.assertEqual(self.visible(True, 0), {"state": "hidden", "revision": 1})
        self.assertEqual(self.read(self.design)["status"], "hidden")
        self.assertEqual(self.read(self.other)["status"], "published")
        self.assertEqual(self.feed(), [self.b_id])
        self.assertEqual(self.http(BASE + "public/" + self.a_id)[0], 404)
        self.assertEqual(self.http(BASE + "public/" + self.b_id)[0], 200)
        with self.assertRaises(VisibilityUnavailable):
            self.visible(False, 0)
        self.assertEqual(self.feed(), [self.b_id])
        self.assertEqual(self.visible(False, 1), {"state": "visible", "revision": 2})
        self.assertEqual(self.feed(), [self.a_id, self.b_id])
        self.assertEqual(self.read(self.design)["status"], "published")
        self.assertEqual(self.read(self.backup), {"fixture": True})

    def test_old_unattributed_media_is_why_the_activation_policy_is_required(self):
        self.seed_media(self.old_id)
        self.put(("expertV2PublicFeed", "recent"), ids=[self.a_id, self.old_id])
        self.put(("config", "expertRecipeQueue"), enabled=True, requireAttributedPublicMedia=False)
        self.visible(True, 0)
        self.assertEqual(self.feed(), [self.old_id])
        self.assertEqual(self.http(BASE + "public/" + self.old_id)[0], 200)
        self.put(("config", "expertRecipeQueue"), enabled=True, requireAttributedPublicMedia=True)
        self.assertEqual(self.feed(), [])
        self.assertEqual(self.http(BASE + "public/" + self.old_id)[0], 404)

    def test_unverified_primitive_and_unmounted_account_path_do_not_mutate(self):
        with self.assertRaises(PermissionError):
            self.visible(True, 0, verified=False)
        for method in ("GET", "POST"):
            self.assertEqual(self.http("/v2/community/account/visibility", method)[0], 404)
        self.assertEqual(self.verify_calls, [])
        self.assertEqual(self.read(self.design)["status"], "published")


if __name__ == "__main__":
    unittest.main()
