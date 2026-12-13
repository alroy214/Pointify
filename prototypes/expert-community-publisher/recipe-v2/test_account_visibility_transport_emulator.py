"""Exercise the unmounted WSGI contract with synthetic providers and the real vector CAS."""
from hashlib import sha256
from io import BytesIO
import json
import os
import unittest
from uuid import uuid4

from account_visibility_transport import DEMO, PROJECT, ROUTE, visibility_wsgi
from firestore_server import Firestore


@unittest.skipUnless(os.environ.get("FIRESTORE_EMULATOR_HOST"), "requires disposable local Firestore")
class VisibilityTransportEmulatorTest(unittest.TestCase):
    def setUp(self):
        self.db = Firestore(DEMO, emulator=True)
        self.a, self.b = "synthetic_a_" + uuid4().hex, "synthetic_b_" + uuid4().hex
        self.a_design, self.b_design = ("designs", self.a + "_1"), ("designs", self.b + "_1")
        self.put(self.a_design, ownerUid=self.a, slot="1", status="published", fixture=17)
        self.put(self.b_design, ownerUid=self.b, slot="1", status="published", fixture=18)
        self.config = ("config", "expertRecipeQueue")
        self.put(self.config, requireAttributedPublicMedia=True)
        self.backup = ("pointifyPrivateBackups", self.a, "snapshots", "current")
        self.put(self.backup, fixture="intact")
        self.audit = ("syntheticVisibilityProof", self.a)
        self.put(self.audit, attributed=True)
        self.app = self.build()

    def put(self, path, **fields):
        self.db.request("POST", ":commit", {"writes": [self.db.write(path, fields)]})

    def get(self, path):
        def plan(tx):
            row, = self.db.read(tx, path)
            return row.fields if row else None, []
        return self.db.transact(plan, read_only=True)

    def verify_identity(self, bearer):
        users = {"owner-a": self.a, "owner-b": self.b, "wrong-project": self.a,
                 "wrong-sub": self.a, "unverified": self.a}
        if bearer not in users:
            raise PermissionError
        uid = users[bearer]
        return {
            "uid": uid, "sub": self.b if bearer == "wrong-sub" else uid,
            "email_verified": bearer != "unverified",
            "iss": "https://securetoken.google.com/" + PROJECT,
            "aud": "different-project" if bearer == "wrong-project" else PROJECT,
        }

    def app_verifier(self, proof, actor):
        return actor.project == PROJECT and {"proof-a": self.a, "proof-b": self.b}.get(proof) == actor.uid

    def provenance(self, db, tx, uid):
        row, = db.read(tx, ("syntheticVisibilityProof", uid))
        return bool(row and row.fields.get("attributed") is True)

    def build(self, **overrides):
        providers = dict(verify_firebase=self.verify_identity, verify_app=self.app_verifier,
                         prove_attribution=self.provenance, demo=True)
        return visibility_wsgi(self.db, **(providers | overrides))

    def call(self, data=None, *, token="owner-a", proof="proof-a", raw=None, env=None, app=None):
        app = app or self.app
        content = raw if raw is not None else (json.dumps(data).encode() if data is not None else b"")
        e = {
            "REQUEST_METHOD": "POST" if data is not None or raw is not None else "GET",
            "PATH_INFO": ROUTE, "CONTENT_TYPE": "application/json",
            "HTTP_AUTHORIZATION": "Bearer " + token if token is not None else "",
            "HTTP_X_POINTIFY_APP_PROOF": proof, "CONTENT_LENGTH": str(len(content)), "wsgi.input": BytesIO(content),
        } | (env or {})
        response = []
        wire = b"".join(app(e, lambda status, h: response.append((int(status.split()[0]), dict(h)))))
        status, headers = response[0]
        self.assertEqual(headers["Cache-Control"], "no-store")
        self.assertNotIn(self.a.encode(), wire)
        self.assertNotIn(self.b.encode(), wire)
        return status, json.loads(wire)

    def healthy(self):
        self.assertEqual(self.get(self.a_design)["status"], "published")
        self.assertEqual(self.get(self.b_design)["status"], "published")
        self.assertIsNone(self.get(("communityVectorAccountVisibility", self.a)))

    def test_review_hide_restore_actual_owner_markers_and_exact_revision(self):
        self.assertEqual(self.call(), (200, {"hidden": False, "revision": "0"}))
        self.assertEqual(self.call({"hidden": True, "expectedRevision": "0"}),
                         (200, {"hidden": True, "revision": "1"}))
        self.assertEqual(self.get(self.a_design)["status"], "hidden")
        self.assertEqual(self.get(self.b_design)["status"], "published")
        fingerprint = sha256(self.a.encode()).hexdigest()
        self.assertEqual(self.get(("communityAccountVisibility", fingerprint)), {"state": "hidden", "revision": 1})
        self.assertEqual(self.call({"hidden": False, "expectedRevision": "0"})[0], 409)
        self.assertEqual(self.get(self.a_design)["status"], "hidden")
        self.assertEqual(self.call({"hidden": False, "expectedRevision": "1"}),
                         (200, {"hidden": False, "revision": "2"}))
        self.assertEqual(self.get(self.a_design), {"ownerUid": self.a, "slot": "1", "status": "published", "fixture": 17})
        self.assertEqual(self.get(self.backup), {"fixture": "intact"})

    def test_missing_app_gate_or_identity_provider_is_unavailable(self):
        for providers in ({"verify_firebase": None}, {"verify_app": None}, {"prove_attribution": None}, {"demo": False}):
            with self.subTest(providers=providers):
                self.assertEqual(self.call({"hidden": True, "expectedRevision": "0"}, app=self.build(**providers))[0], 503)
        self.healthy()

    def test_forged_uid_credentials_or_app_binding_never_touch_other_account(self):
        good = {"hidden": True, "expectedRevision": "0"}
        self.assertEqual(self.call(good | {"uid": self.b})[0], 400)
        for token, proof in ((None, "proof-a"), ("unverified", "proof-a"), ("wrong-project", "proof-a"),
                             ("wrong-sub", "proof-a"), ("owner-b", "proof-a"), ("owner-a", ""),
                             ("owner-a", None), ("owner-a", "unconfigured")):
            with self.subTest(token=token, proof=proof):
                self.assertEqual(self.call(good, token=token, proof=proof)[0], 403)
        self.healthy()

    def test_invalid_or_missing_decimal_revision_and_extra_arguments_fail_closed(self):
        for revision in (None, True, 0, "", "00", "-1", "1e2", " 0", "9223372036854775808", "٠"):
            with self.subTest(revision=revision):
                self.assertEqual(self.call({"hidden": True, "expectedRevision": revision})[0], 400)
        self.assertEqual(self.call({"hidden": True})[0], 400)
        self.assertEqual(self.call(raw=b'{"hidden":true,"hidden":false,"expectedRevision":"0"}')[0], 400)
        self.assertEqual(self.call(env={"QUERY_STRING": "uid=other"})[0], 400)
        self.assertEqual(self.call(env={"PATH_INFO": ROUTE + "/other"})[0], 404)
        self.healthy()

    def test_hidden_marker_cannot_claim_success_if_a_public_row_still_exists(self):
        self.put(("communityVectorAccountVisibility", self.a), state="hidden", revision=1)
        self.put(("communityAccountVisibility", sha256(self.a.encode()).hexdigest()), state="hidden", revision=1)
        self.assertEqual(self.call()[0], 409)
        self.assertEqual(self.call({"hidden": True, "expectedRevision": "1"})[0], 409)
        self.assertEqual(self.get(self.a_design)["status"], "published")

    def test_readiness_or_unknown_legacy_inventory_stops_review_and_write(self):
        good = {"hidden": True, "expectedRevision": "0"}
        self.put(self.config, enabled=True)
        self.assertEqual(self.call()[0], 409)
        self.assertEqual(self.call(good)[0], 409)
        self.put(self.config, requireAttributedPublicMedia=True)
        self.put(self.audit, attributed=False)
        self.assertEqual(self.call()[0], 409)
        self.assertEqual(self.call(good)[0], 409)
        self.put(self.audit, attributed=True)
        self.put(("designs", "legacy_" + self.a), ownerUid=self.a, slot="1", status="published")
        self.assertEqual(self.call()[0], 409)
        self.assertEqual(self.call(good)[0], 409)
        self.healthy()


if __name__ == "__main__":
    unittest.main()
