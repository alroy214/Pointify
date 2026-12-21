"""Synthetic RS256 and fixed HTTP boundary; no network, authorities, or provider credentials."""
import base64
import datetime as dt
from io import BytesIO
import json
import os
import time
import unittest
from unittest.mock import patch

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding, rsa
from requests.adapters import HTTPAdapter
from requests import Response

from preview_visibility_firebase_rest import (
    CERT_URL, IDENTITY_TOOLKIT_SCOPE, LOOKUP_URL, PreviewIdentityToolkitAuthority, preview_rest_firebase_verifier,
)
from visibility_app_proof_demo import ISSUER, PROJECT

_UID = "synthetic_owner"
_ACCESS = "synthetic-scope-token"
_KID = "fixture-key"


class FirebaseRestVerifierTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.key = rsa.generate_private_key(65537, 2048)
        cls.wrong_key = rsa.generate_private_key(65537, 2048)
        name = x509.Name([x509.NameAttribute(x509.NameOID.COMMON_NAME, "Synthetic Firebase cert")])
        now = dt.datetime.now(dt.timezone.utc)
        cert = (x509.CertificateBuilder().subject_name(name).issuer_name(name).public_key(cls.key.public_key())
                .serial_number(x509.random_serial_number()).not_valid_before(now-dt.timedelta(minutes=1))
                .not_valid_after(now+dt.timedelta(minutes=3)).sign(cls.key, hashes.SHA256()))
        cls.pem = cert.public_bytes(serialization.Encoding.PEM).decode("ascii")

    def setUp(self):
        self.now = int(time.time())
        self.claims = dict(iss=ISSUER, aud=PROJECT, sub=_UID, firebase={},
                           email_verified=True, auth_time=self.now-20, iat=self.now-10, exp=self.now+120)
        self.certs = {_KID:self.pem}
        self.account = {"users":[{"localId":_UID, "validSince":str(self.claims["iat"])}]}
        self.cert_status = self.lookup_status = 200
        self.requests = []
        self.token_calls = 0
        self.extra_headers = {}
        self.raw = {}
        self.after_lookup = None
        self.authority = PreviewIdentityToolkitAuthority(PROJECT, IDENTITY_TOOLKIT_SCOPE, self.token)
        self.addCleanup(patch.stopall)
        patch.dict(os.environ, {"GOOGLE_CLOUD_PROJECT":PROJECT,
                                "HTTPS_PROXY":"http://127.0.0.1:9"}, clear=True).start()
        patch.object(HTTPAdapter, "send", autospec=True, side_effect=self.send).start()
        self.verify = preview_rest_firebase_verifier(self.authority, enabled=True)

    def token(self):
        self.token_calls += 1
        return _ACCESS

    def signed(self, replace=None, *, omit=None, key=None, header=None):
        def b64(payload):
            return base64.urlsafe_b64encode(json.dumps(payload).encode()).rstrip(b"=")
        claims = self.claims | (replace or {})
        if omit:
            del claims[omit]
        head = b64({"alg":"RS256", "kid":_KID} | (header or {}))
        msg = head + b"." + b64(claims)
        signature = (key or self.key).sign(msg, padding.PKCS1v15(), hashes.SHA256())
        return (msg + b"." + base64.urlsafe_b64encode(signature).rstrip(b"=")).decode()

    def send(self, _adapter, req, **kwargs):
        self.requests.append((req, kwargs))
        self.assertIn(req.url, (CERT_URL, LOOKUP_URL))
        self.assertEqual(kwargs["timeout"], (2, 2))
        self.assertTrue(kwargs["stream"])
        self.assertEqual(dict(kwargs["proxies"]), {})
        self.assertEqual(req.headers["Accept-Encoding"], "identity")
        if req.url == CERT_URL:
            self.assertEqual(req.method, "GET")
            self.assertNotIn("Authorization", req.headers)
            obj, status = self.certs, self.cert_status
        else:
            self.assertEqual(req.method, "POST")
            self.assertEqual(req.headers["Authorization"], "Bearer " + _ACCESS)
            self.assertEqual(json.loads(req.body), {"localId":[_UID]})
            obj, status = self.account, self.lookup_status
            if self.after_lookup:
                self.after_lookup()
        response = Response()
        response.url, response.request, response.status_code = req.url, req, status
        response.headers.update({"Content-Type":"application/json; charset=utf-8"} | self.extra_headers)
        response.raw = BytesIO(self.raw.get(req.url, json.dumps(obj).encode("utf-8")))
        return response

    def test_neither_environment_nor_wrong_scope_can_supply_authority(self):
        for disabled in (None, object(), PreviewIdentityToolkitAuthority("other", IDENTITY_TOOLKIT_SCOPE, self.token),
                         PreviewIdentityToolkitAuthority(PROJECT, "https://www.googleapis.com/auth/cloud-platform", self.token)):
            self.assertIsNone(preview_rest_firebase_verifier(disabled, enabled=True))
        self.assertIsNone(preview_rest_firebase_verifier(self.authority))
        with patch.dict(os.environ, {"FIREBASE_AUTH_EMULATOR_HOST":"127.0.0.1:9099"}):
            self.assertIsNone(preview_rest_firebase_verifier(self.authority, enabled=True))
            with self.assertRaises(PermissionError):
                self.verify(self.signed())
        self.assertEqual(self.requests, [])
        self.assertEqual(self.token_calls, 0)

    def test_signature_and_scoped_authority_success_normalizes_uid_and_preserves_auth_time(self):
        result = self.verify(self.signed())
        self.assertEqual(result, {k:self.claims[k] for k in ("sub","aud","iss","email_verified","iat","exp","auth_time")}
                         | {"uid":_UID})
        self.assertEqual(self.token_calls, 1)
        self.assertEqual([req.url for req,_ in self.requests], [CERT_URL, LOOKUP_URL])

    def test_bad_cert_or_token_is_rejected_before_any_authority_lookup(self):
        cases = [
            self.signed(key=self.wrong_key), self.signed(header={"kid":"unknown"}),
            self.signed(header={"alg":"ES256"}), self.signed(header={"jku":"https://example.invalid"}),
            self.signed({"iss":"https://securetoken.google.com/other"}), self.signed({"aud":"wrong"}),
            self.signed({"exp":self.now-15}), self.signed({"iat":self.now+20}), self.signed(omit="auth_time"),
            self.signed({"auth_time":self.now}), self.signed({"uid":"synthetic_neighbor"}),
            self.signed({"email_verified":False}), self.signed({"firebase":{"tenant":"synthetic"}}),
        ]
        for token in cases:
            with self.assertRaises(PermissionError):
                self.verify(token)
        self.certs = {"keys":[]}
        with self.assertRaises(PermissionError):
            self.verify(self.signed())
        self.assertEqual(self.token_calls, 0)
        self.assertTrue(all(req.url == CERT_URL for req,_ in self.requests))

    def test_wrong_or_denied_account_and_revocation_fail_closed(self):
        good = self.account["users"][0]
        for rows in ([], [good,good], [good | {"localId":"synthetic_neighbor"}],
                     [good | {"disabled":True}], [good | {"disabled":"false"}],
                     [good | {"validSince":str(self.claims["iat"]+1)}], [good | {"validSince":"-1"}],
                     [good | {"tenantId":"synthetic"}]):
            self.account = {"users":rows}
            with self.assertRaises(PermissionError):
                self.verify(self.signed())
        self.account = {"users":[good]}
        self.lookup_status = 403
        with self.assertRaises(PermissionError):
            self.verify(self.signed())

    def test_redirects_and_oversized_or_ambiguous_replies_are_refused(self):
        self.extra_headers = {"Location":"https://untrusted.invalid/"}
        self.cert_status = 302
        with self.assertRaises(PermissionError):
            self.verify(self.signed())
        self.assertEqual([req.url for req,_ in self.requests], [CERT_URL])
        self.cert_status = 200
        self.extra_headers = {}
        self.raw = {LOOKUP_URL:b" " * 65537}
        with self.assertRaises(PermissionError):
            self.verify(self.signed())
        self.raw = {LOOKUP_URL:b'{"users":[],"users":[{"localId":"synthetic_owner"}]}'}
        with self.assertRaises(PermissionError):
            self.verify(self.signed())
        self.raw = {}
        self.lookup_status = 302
        self.extra_headers = {"Location":"https://untrusted.invalid/"}
        with self.assertRaises(PermissionError):
            self.verify(self.signed())
        self.assertTrue(all(req.url in (CERT_URL, LOOKUP_URL) for req,_ in self.requests))

    def test_expiry_during_lookup_is_rejected(self):
        with patch("preview_visibility_firebase_rest.time", side_effect=[self.now,self.claims["exp"]]):
            with self.assertRaises(PermissionError):
                self.verify(self.signed())
