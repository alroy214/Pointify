"""Network-free operator staging proof; only fabricated fixtures."""
import unittest

from stage_creator_fixture import PROJECT, SCOPE, authorized_projection
from firestore_server import Timestamp, fields, native_erasure_operation_path

UID = "fixture_actor"
OP = native_erasure_operation_path(UID)[1]
PERMIT = {"schema": 1, "scope": SCOPE, "uid": UID, "generation": 44, "slot": "1",
          "handle": "pixel_otter_0000", "publishedAt": "2026-12-19T10:00:00Z", "alias": "1" * 32,
          "item": "2" * 32, "rulesSha256": "3" * 64}


class Fixture:
    prefix = f"projects/{PROJECT}/databases/(default)/documents"

    def __init__(self):
        self.docs = {
            ("config", "community"): {"enabled": True, "publicReadEnabled": True},
            ("communityAccountErasureAccountGenerations", UID): {"createdAtMs": 44},
            ("profiles", UID): {"handle": PERMIT["handle"], "displayName": PERMIT["handle"]},
            ("designs", UID + "_1"): {"ownerUid": UID, "slot": "1", "title": "Pointer 1",
                "status": "published", "version": 1, "hasImage": False,
                "publishedAt": Timestamp(PERMIT["publishedAt"])},
        }
        self.writes = []
        self.omit = False

    def path(self, parts):
        return self.prefix + "/" + "/".join(parts)

    def request(self, method, endpoint, payload):
        assert (method, endpoint, payload["transaction"]) == ("POST", ":batchGet", "fixture-transaction")
        entries = []
        for name in payload["documents"]:
            parts = tuple(name.removeprefix(self.prefix + "/").split("/"))
            doc = self.docs.get(parts)
            entries.append({"missing": name} if doc is None else {"found": {
                "name": name, "updateTime": "2026-12-19T10:00:00Z", "fields": fields(doc),
            }})
        return entries[:-1] if self.omit else entries

    def write(self, path, data, *, exists):
        assert exists is False
        return path, data

    def transact(self, callback, *, read_only):
        label, writes = callback("fixture-transaction")
        assert not (read_only and writes)
        for path, docs in writes:
            assert path not in self.docs
            self.docs[path] = docs
        self.writes.extend(writes)
        return label


class OperatorFixtureTest(unittest.TestCase):
    def test_preview_dry_run_then_four_creates_and_idempotence(self):
        store = Fixture()
        self.assertEqual(authorized_projection(store, PERMIT), "ready-to-stage-four")
        self.assertFalse(store.writes)
        self.assertEqual(authorized_projection(store, PERMIT, stage=True), "staged-four")
        self.assertEqual(len(store.writes), 4)
        for path, doc in store.writes:
            if path[0] == "publicCreatorProfiles":
                self.assertNotIn(UID, repr((path, doc)))
                self.assertEqual(set(doc), {"alias", "name", "items"} if len(path) == 2 else {"id", "title"})
        self.assertEqual(authorized_projection(store, PERMIT, stage=True), "already-staged")
        self.assertEqual(len(store.writes), 4)

    def test_closed_live_gate_required(self):
        store = Fixture()
        store.docs[("config", "community")]["publicCreatorSplitEnabled"] = True
        with self.assertRaises(ValueError):
            authorized_projection(store, PERMIT, stage=True)
        self.assertFalse(store.writes)

    def test_hidden_modified_recreated_partial_and_dual_spelling_erasure_deny(self):
        for key in (OP, OP.upper()):
            for name in ("communityAccountErasureOperations", "communityAccountErasureOwnerFences"):
                store = Fixture()
                store.docs[(name, key)] = {"state": "ready"}
                with self.assertRaises(ValueError):
                    authorized_projection(store, PERMIT, stage=True)
                self.assertFalse(store.writes)
        for mutation in (
            lambda db: db.docs[("designs", UID + "_1")].update(status="hidden"),
            lambda db: db.docs[("profiles", UID)].update(handle="pixel_fox_0001"),
            lambda db: db.docs[("communityAccountErasureAccountGenerations", UID)].update(createdAtMs=45),
            lambda db: db.docs.update({("communityVectorOwnerVisibility", UID): {"state": "hidden"}}),
            lambda db: db.docs.update({("publicCreatorProfiles", PERMIT["alias"]): {"alias": "other"}}),
            lambda db: setattr(db, "omit", True),
        ):
            store = Fixture()
            mutation(store)
            with self.assertRaises(ValueError):
                authorized_projection(store, PERMIT, stage=True)
            self.assertFalse(store.writes)


if __name__ == "__main__":
    unittest.main()
