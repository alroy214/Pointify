"""Offline tests for shared creator enrollment and a real Expert publish caller."""
from datetime import datetime, timezone
from hashlib import sha256
from types import SimpleNamespace
import unittest

from creator_portfolio_enrollment import (
    PREFIX, CreatorEnrollmentUnavailable, capture_creator_enrollment, resolve_creator_enrollment,
)
from firestore_server import Document, Timestamp, fields, native_erasure_operation_path
from publication_gateway import _publish

UID = "VerifiedOwner"
KEY = sha256(UID.encode()).hexdigest()
GENERATION = 1_700_000_000_000
ORIGIN = Timestamp("2026-12-20T22:00:00Z")
STAMP = datetime(2026, 12, 20, 22, 0, 1, tzinfo=timezone.utc)
ALIAS = "a" * 32
JOB = "b" * 64
PNG = b"synthetic reviewed PNG"
DIGEST = sha256(PNG).hexdigest()
TX = "synthetic-exact-transaction"


class State:
    prefix = PREFIX

    def __init__(self):
        self.rows = {
            ("config", "community"): {"enabled": True, "publicReadEnabled": True, "writesEnabled": True},
            ("profiles", UID): {"handle": "lunar_otter_1234", "displayName": "lunar_otter_1234"},
            ("communityAccountErasureAccountGenerations", UID): {"createdAtMs": GENERATION},
        }

    def path(self, parts):
        return self.prefix + "/" + "/".join(parts)

    def read(self, tx, *paths, require_complete, mask=None):
        assert tx == TX and require_complete
        result = []
        for path in paths:
            if path not in self.rows:
                result.append(None)
                continue
            values = self.rows[path]
            if mask is not None:
                values = {key: value for key, value in values.items() if key in mask}
            result.append(Document(ORIGIN.value, values))
        return result

    def write(self, path, values, *, exists):
        assert not exists
        return {"update": {"name": self.path(path), "fields": fields(values)}, "currentDocument": {"exists": False}}

    def enroll(self, alias=ALIAS, origin=ORIGIN):
        return capture_creator_enrollment(
            self, TX, uid=UID, verified_publication_origin=origin,
            new_alias=lambda _: alias, new_key=lambda _: b"k" * 32,
        )

    def apply(self, writes):
        from firestore_server import decode_fields
        for write in writes:
            item = write["update"]
            path = tuple(item["name"].removeprefix(self.prefix + "/").split("/"))
            if write.get("currentDocument") == {"exists": False}:
                assert path not in self.rows
            self.rows[path] = decode_fields(item["fields"])


class CreatorEnrollmentTests(unittest.TestCase):
    def test_one_shared_alias_and_cursor_key_with_retirement_on_generation_change(self):
        db = State()
        first, writes = db.enroll()
        self.assertEqual(2, len(writes))
        self.assertTrue(all(write["currentDocument"] == {"exists": False} for write in writes))
        db.apply(writes)
        next_scope, repeat = db.enroll(alias="c" * 32)
        self.assertEqual(first, next_scope)
        self.assertEqual([], repeat)
        self.assertEqual(first, resolve_creator_enrollment(db, TX, ALIAS))
        db.rows[("communityAccountErasureAccountGenerations", UID)] = {"createdAtMs": GENERATION + 1}
        with self.assertRaises(CreatorEnrollmentUnavailable):
            resolve_creator_enrollment(db, TX, ALIAS)
        with self.assertRaises(CreatorEnrollmentUnavailable):
            db.enroll()
        updated, _ = db.enroll(alias="c" * 32)
        self.assertNotEqual(first.alias, updated.alias)

    def test_no_guess_no_invented_handle_no_prior_generation_or_erasure(self):
        db = State()
        with self.assertRaises(CreatorEnrollmentUnavailable):
            resolve_creator_enrollment(db, TX, "f" * 32)
        with self.assertRaises(CreatorEnrollmentUnavailable):
            db.enroll(origin=Timestamp("2000-01-01T00:00:00Z"))
        with self.assertRaises(CreatorEnrollmentUnavailable):
            db.enroll(origin=None)
        db.rows[("profiles", UID)]["displayName"] = "unverified"
        with self.assertRaises(CreatorEnrollmentUnavailable):
            db.enroll()
        db.rows[("profiles", UID)]["displayName"] = "lunar_otter_1234"
        scope, writes = db.enroll()
        db.apply(writes)
        ops, erase = native_erasure_operation_path(UID)
        for path in [
            (ops, erase), (ops, erase.upper()),
            ("communityAccountErasureOwnerFences", erase), ("communityAccountErasureOwnerFences", erase.upper()),
            ("communityVectorAccountVisibility", UID), ("communityVectorOwnerVisibility", UID),
            ("communityAccountVisibility", KEY),
        ]:
            db.rows[path] = {"state": "hidden"}
            with self.assertRaises(CreatorEnrollmentUnavailable):
                resolve_creator_enrollment(db, TX, scope.alias)
            with self.assertRaises(CreatorEnrollmentUnavailable):
                db.enroll()
            del db.rows[path]

    def test_actual_expert_publish_commits_same_transaction_and_exports_no_binding_details(self):
        core = State()
        core.rows[("config", "expertRecipeQueue")] = {"enabled": True, "verifiedUsersEnabled": True}
        core.rows[("expertV2TrustedJobs", KEY + "-" + JOB)] = {
            "status": "ready", "owner": KEY, "reviewSha256": DIGEST,
        }
        core.rows[("expertV2PrivateReviews", KEY + "-" + JOB)] = {
            "ownerUid": UID, "createdAt": ORIGIN, "payload": PNG, "sha256": DIGEST,
            "mime": "image/png", "hotspotX": .5, "hotspotY": .5,
        }
        committed = []
        def request(operation, body):
            if operation == "beginTransaction":
                return {"transaction": TX}
            assert body["transaction"] == TX
            if operation == "rollback":
                return {}
            if operation == "commit":
                committed.append(body["writes"])
                core.apply(body["writes"])
                return {}
            assert operation == "batchGet"
            found = []
            for name in body["documents"]:
                path = tuple(name.removeprefix(PREFIX + "/").split("/"))
                if path in core.rows:
                    found.append({"found": {"name": name, "fields": fields(core.rows[path])}})
                else:
                    found.append({"missing": name})
            return found

        client = SimpleNamespace(client=core, request=request, path=lambda name: core.path(name.split("/")))
        published = _publish(client, UID, JOB, DIGEST, lambda: STAMP, creator_enrollment=True)
        self.assertEqual(1, len(committed))
        self.assertEqual(6, len(committed[0]))
        public = core.rows[("expertV2PublicMedia", published)]
        self.assertEqual(PNG, public["payload"])
        self.assertFalse({"uid", "alias", "generation", "cursorKey"} & public.keys())
        alias, = [key for collection, key in core.rows if collection == "creatorPortfolioAliasEnrollments"]
        self.assertEqual(UID, resolve_creator_enrollment(core, TX, alias).uid)
        self.assertEqual(published, _publish(client, UID, JOB, DIGEST, lambda: STAMP, creator_enrollment=True))
        self.assertEqual(1, len(committed))
