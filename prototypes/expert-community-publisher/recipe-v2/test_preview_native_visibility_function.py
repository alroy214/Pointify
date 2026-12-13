import io
import json
import os
from unittest.mock import patch
from urllib.request import Request, urlopen
import unittest

from account_visibility_transport import PROJECT as AUTH_PROJECT, ROUTE
from durable_visibility_proof_demo import COLLECTION, PROJECT
from firestore_server import Firestore
from preview_native_visibility_function import PreviewNativeVisibilityFunction, _QUOTA
from vector_account_visibility import VisibilityUnavailable
from visibility_app_proof_demo import ISSUER, PACKAGE, VerifiedAppAttestation

A, B = "synthetic_owner", "synthetic_neighbor"
DA, DB = ("designs", A + "_1"), ("designs", B + "_1")
ATTESTED = "a" * 64
FLAG = ("config", "expertRecipeQueue")


@unittest.skipUnless(os.getenv("FIRESTORE_EMULATOR_HOST"), "local synthetic Firestore only")
class NativeVisibilityFunctionTest(unittest.TestCase):
    def setUp(self):
        self.db = Firestore(PROJECT, emulator=True)
        host = os.environ["FIRESTORE_EMULATOR_HOST"]
        with urlopen(Request(f"http://{host}/emulator/v1/projects/{PROJECT}/databases/(default)/documents",
                             method="DELETE"), timeout=5):
            pass
        self.now = 1_800_000_000
        self.revoked = False
        self.ready = self.attributed = True
        self.put(DA, ownerUid=A, slot="1", status="published")
        self.put(DB, ownerUid=B, slot="1", status="published")
        self.put(FLAG, requireAttributedPublicMedia=True)
        self.service = self.build()

    def identity(self, bearer):
        if self.revoked:
            raise PermissionError
        uid = {"owner-token": A, "owner-refreshed": A, "other-token": B}[bearer]
        return dict(uid=uid, sub=uid, aud=AUTH_PROJECT, iss=ISSUER, email_verified=True, iat=self.now - 5,
                    exp=self.now + 180)

    def attestation(self, evidence, *, expected_nonce):
        if evidence != "synthetic-provider." + expected_nonce:
            raise PermissionError
        return VerifiedAppAttestation(AUTH_PROJECT, PACKAGE, ATTESTED, expected_nonce, self.now + 30)

    def admission(self, db, tx, kind, principal_hash, now):
        p = (_QUOTA, principal_hash)
        row, = db.read(tx, p)
        count = row.fields["count"] if row else 0
        if count >= 8:
            raise PermissionError
        return [db.write(p, {"count":count + 1}, version=row.version if row else None, exists=False if not row else None)]

    def build(self, **overrides):
        kwargs = dict(enabled=True, demo=True, verify_firebase_revoked_checked=self.identity,
                      verify_registered_app=self.attestation, registered_cert_sha256=ATTESTED, clock=lambda:self.now,
                      admit_proof=self.admission, prove_attribution=lambda db,tx,uid:self.attributed,
                      prove_receipt_storage_ready=lambda db:self.ready)
        return PreviewNativeVisibilityFunction(self.db, **(kwargs | overrides))

    def put(self, path, **fields):
        self.db.request("POST", ":commit", {"writes":[self.db.write(path, fields)]})

    def get(self, path):
        return self.db.transact(lambda tx: (self.db.read(tx, path)[0], []), read_only=True)

    def ticket(self, *, action="hide", revision="0", bearer="owner-token", service=None):
        service = service or self.service
        args = dict(bearer=bearer, action=action, revision=revision)
        challenge = service.challenge(**args)
        return service.issue(**args, challenge=challenge, evidence="synthetic-provider." + challenge)

    def call(self, *, payload=None, proof="", bearer="owner-token", service=None, extra=None):
        body = json.dumps(payload).encode("ascii") if payload is not None else b""
        request = {"PATH_INFO":ROUTE, "REQUEST_METHOD":"POST" if payload is not None else "GET",
                   "HTTP_AUTHORIZATION":"Bearer " + bearer, "HTTP_X_POINTIFY_APP_PROOF":proof,
                   "CONTENT_LENGTH":str(len(body)), "CONTENT_TYPE":"application/json",
                   "wsgi.input":io.BytesIO(body)} | (extra or {})
        out = []
        response = b"".join((service or self.service)(request, lambda status, hdr:out.append((status, dict(hdr)))))
        self.assertNotIn(A.encode(), response)
        self.assertEqual(out[0][1]["Cache-Control"], "no-store")
        return int(out[0][0].split()[0]), json.loads(response)

    def status(self, path=DA):
        return self.get(path).fields["status"]

    def test_two_instances_review_hide_restore_atomic_receipt_and_no_neighbor(self):
        other = self.build()
        self.assertEqual(self.call(proof=self.ticket(action="review", revision=None), service=other),
                         (200, {"hidden":False, "revision":"0"}))
        ticket = self.ticket()
        request = self.db.request
        commits = []
        def spy(method, suffix, body=None):
            if suffix == ":commit":
                commits.append(body["writes"])
            return request(method, suffix, body)
        with patch.object(self.db, "request", side_effect=spy):
            self.assertEqual(self.call(proof=ticket, payload={"hidden":True,"expectedRevision":"0"}, service=other),
                             (200, {"hidden":True, "revision":"1"}))
        self.assertEqual(len(commits), 1)
        self.assertEqual(len(commits[0]), 4)
        self.assertIn("/" + COLLECTION + "/", commits[0][0]["delete"])
        self.assertEqual(self.call(proof=ticket, payload={"hidden":True,"expectedRevision":"0"})[0], 403)
        self.assertEqual(self.status(DB), "published")
        self.assertEqual(self.call(proof=self.ticket(action="restore", revision="1"),
                                   payload={"hidden":False,"expectedRevision":"1"}),
                         (200, {"hidden":False,"revision":"2"}))

    def test_missing_verifier_storage_provider_or_explicit_enable_is_no_go(self):
        for opts in (dict(enabled=False), dict(verify_firebase_revoked_checked=None), dict(verify_registered_app=None),
                     dict(admit_proof=None), dict(prove_attribution=None), dict(registered_cert_sha256=""),
                     dict(prove_receipt_storage_ready=None), dict(demo=False)):
            with self.subTest(opts=opts):
                s = self.build(**opts)
                with patch.object(self.db, "request", side_effect=AssertionError("unexpected Firestore read")):
                    self.assertEqual(self.call(service=s)[0], 503)
                    with self.assertRaises(VisibilityUnavailable):
                        self.ticket(service=s)
        self.ready = False
        self.assertEqual(self.call()[0], 503)
        self.assertEqual(self.status(), "published")

    def test_unproven_attribution_and_disabled_flag_leave_proof_for_retry_and_state_intact(self):
        ticket = self.ticket()
        body = {"hidden":True,"expectedRevision":"0"}
        self.attributed = False
        self.assertEqual(self.call(proof=ticket, payload=body)[0], 409)
        self.attributed = True
        self.put(FLAG, requireAttributedPublicMedia=False)
        self.assertEqual(self.call(proof=ticket, payload=body)[0], 409)
        self.assertEqual(self.status(), "published")
        self.put(FLAG, requireAttributedPublicMedia=True)
        self.assertEqual(self.call(proof=ticket, payload=body)[0], 200)

    def test_python_native_wire_rejects_cross_account_action_revision_revocation_and_bad_json(self):
        ticket = self.ticket()
        for bearer in ("other-token", "owner-refreshed"):
            self.assertEqual(self.call(bearer=bearer, proof=ticket, payload={"hidden":True,"expectedRevision":"0"})[0], 403)
        for body in ({"hidden":False,"expectedRevision":"0"}, {"hidden":True,"expectedRevision":"1"}):
            self.assertEqual(self.call(proof=ticket,payload=body)[0],403)
        for body in ({"hidden":True,"expectedRevision":"00"}, {"hidden":True,"expectedRevision":"0","uid":B}):
            self.assertEqual(self.call(proof=ticket,payload=body)[0],400)
        self.revoked = True
        self.assertEqual(self.call(proof=ticket,payload={"hidden":True,"expectedRevision":"0"})[0],403)
        self.assertEqual(self.status(), "published")

    def test_proof_admission_rate_and_quota_path_guard(self):
        for _ in range(4):
            self.ticket()
        with self.assertRaises(PermissionError):
            self.ticket()
        wrong = self.build(admit_proof=lambda db, tx, kind, key, now:[db.write(DB, {"status":"hidden"})])
        with self.assertRaises(PermissionError):
            self.ticket(service=wrong)
        self.assertEqual(self.status(DB), "published")
