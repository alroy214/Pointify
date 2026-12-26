"""Pure synthetic tests; no Firebase, host credentials, or live network."""
import json
from unittest import TestCase, mock
from hashlib import sha256

import generation_enrollment as gen


class FakeDB:
    def __init__(self):
        self.docs = {"config/privateBackup": {
            "enabled": {"booleanValue": True}, "namedProfilesEnabled": {"booleanValue": True}
        }}
        self.writes = []
        self.corrupt = None

    def path(self, name):
        return name

    def request(self, op, body):
        if op == "beginTransaction":
            return {"transaction": "fixture"}
        if op == "batchGet":
            assert body["transaction"] == "fixture"
            rows = [{"found": {"name": p, "fields": self.docs[p]}} if p in self.docs
                    else {"missing": p} for p in body["documents"]]
            if self.corrupt == "missing":
                rows.pop()
            elif self.corrupt == "duplicate":
                rows.append(rows[0])
            return rows
        if op == "rollback":
            assert body == {"transaction": "fixture"}
            return {}
        assert op == "commit" and body["transaction"] == "fixture"
        write, = body["writes"]
        assert write["currentDocument"] == {"exists": False}
        value = write["update"]
        assert value["name"] not in self.docs
        self.docs[value["name"]] = value["fields"]
        self.writes.append(value)


UID = "synthetic-fixture"
GEN = "communityAccountErasureAccountGenerations/" + UID
CLAIMS = {"sub": UID, "email_verified": True, "auth_time": 19, "iat": 20}
ACCOUNT = {"localId": UID, "createdAt": "15700", "emailVerified": True, "validSince": "17"}
TOKEN = "synthetic.claim.signature"


class GenerationEnrollmentTest(TestCase):
    def test_idempotent_and_does_not_replace_trusted_generation(self):
        db = FakeDB()
        gen.provision(db, UID, 15700)
        gen.provision(db, UID, 15700)
        self.assertEqual(db.writes, [{"name": GEN, "fields": {"createdAtMs": {"integerValue": "15700"}}}])
        with self.assertRaises(gen.EnrollmentUnavailable):
            gen.provision(db, UID, 15800)
        self.assertEqual(len(db.writes), 1)

    def test_block_fence_missing_config_partial_or_duplicate_transaction_reads(self):
        key = sha256(("pointify-preview-erasure:" + UID).encode()).hexdigest()
        for collection in ("communityAccountErasureOperations", "communityAccountErasureOwnerFences"):
            for slot in (key, key.upper()):
                db = FakeDB()
                db.docs[collection + "/" + slot] = {}
                with self.assertRaises(gen.EnrollmentUnavailable):
                    gen.provision(db, UID, 15700)
                self.assertEqual(db.writes, [])
        for defect in (None, "missing", "duplicate"):
            db = FakeDB()
            db.corrupt = defect
            if defect is None:
                del db.docs["config/privateBackup"]["namedProfilesEnabled"]
            with self.assertRaises(gen.EnrollmentUnavailable):
                gen.provision(db, UID, 15700)
            self.assertEqual(db.writes, [])

    def test_authoritative_identity_generation_and_lookup_scope(self):
        self.assertEqual(gen.verified_generation(CLAIMS, {"users": [ACCOUNT]}), (UID, 15700))
        for update in ({"localId": "other"}, {"emailVerified": False}, {"disabled": True},
                       {"createdAt": "20000"}, {"createdAt": "garbage"}, {"validSince": "20"},
                       {"tenantId": "wrong"}):
            with self.assertRaises(gen.LookupDenied):
                gen.verified_generation(CLAIMS, {"users": [dict(ACCOUNT, **update)]})
        with self.assertRaises(gen.LookupDenied):
            gen.verified_generation(CLAIMS, {"users": [ACCOUNT, ACCOUNT]})
        with self.assertRaises(gen.LookupDenied):
            gen.verified_generation(dict(CLAIMS, email_verified=False), {"users": [ACCOUNT]})

    def test_self_token_lookup_has_no_client_selected_account_or_admin_field(self):
        opener = mock.MagicMock()
        opener.open.return_value.__enter__.return_value.read.return_value = b'{"users":[]}'
        with mock.patch.object(gen, "build_opener", return_value=opener):
            self.assertEqual(gen.account_lookup("AIza" + "Z" * 35)(TOKEN), {"users": []})
        req = opener.open.call_args.args[0]
        self.assertTrue(req.full_url.startswith(gen._LOOKUP + "?key="))
        self.assertEqual(json.loads(req.data), {"idToken": TOKEN})
        self.assertEqual(req.get_method(), "POST")
        self.assertEqual(opener.open.call_args.kwargs, {"timeout": 5})
        with self.assertRaises(gen.EnrollmentUnavailable):
            gen.account_lookup("https://example.invalid")

    def test_http_never_returns_generation_and_rejects_body_before_network(self):
        db = FakeDB()
        verify = mock.Mock(return_value=CLAIMS)
        lookup = mock.Mock(return_value={"users": [ACCOUNT]})
        wsgi = gen.make_enrollment(db, verify, lookup)
        def call(**updates):
            vals = dict(REQUEST_METHOD="POST", CONTENT_LENGTH="0", HTTP_AUTHORIZATION="Bearer " + TOKEN)
            receive = mock.Mock()
            body = wsgi(dict(vals, **updates), receive)
            return receive.call_args.args[0], body
        self.assertEqual(call(CONTENT_LENGTH="1")[0], "400 Bad Request")
        self.assertEqual(call(HTTP_AUTHORIZATION="Bearer not-a-jwt")[0], "401 Unauthorized")
        verify.assert_not_called()
        lookup.assert_not_called()
        self.assertEqual(call(), ("204 No Content", [b""]))
        self.assertEqual(len(db.writes), 1)
        verify.side_effect = ValueError("fixture token rejected")
        self.assertEqual(call()[0], "401 Unauthorized")
        lookup.assert_called_once_with(TOKEN)
