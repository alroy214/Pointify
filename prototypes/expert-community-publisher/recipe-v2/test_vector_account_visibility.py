import copy
from dataclasses import dataclass
import unittest

from vector_account_visibility import change_visibility, suppress_held_design, VisibilityUnavailable

A = "fake_member_a"
B = "fake_member_b"
GATE = ("communityVectorAccountVisibility", A)
SLOT = lambda i: ("designs", f"{A}_{i}")


@dataclass
class Row:
    version: str
    fields: dict


class FakeDB:
    def __init__(self):
        self.rows = {}
        self.serial = 0
        self.on_plan = None
        self.plans = []

    @staticmethod
    def path(path):
        return "/".join(path)

    def put(self, path, **fields):
        self.serial += 1
        self.rows[self.path(path)] = Row(str(self.serial), fields)

    def read(self, snapshot, *paths):
        return [snapshot.get(self.path(path)) for path in paths]

    def request(self, method, suffix, body):
        assert method == "POST" and suffix == ":runQuery"
        query = body["structuredQuery"]
        assert query["limit"] == 11
        uid = query["where"]["fieldFilter"]["value"]["stringValue"]
        transaction = body["transaction"]
        return [{"document": {"name": p}} for p, row in sorted(transaction.items())
                if p.startswith("designs/") and row.fields.get("ownerUid") == uid][:11]

    def write(self, p, fields, version=None, exists=None):
        return dict(path=self.path(p), fields=fields, version=version, exists=exists)

    def transact(self, plan):
        for _ in range(4):
            before = copy.deepcopy(self.rows)
            outcome, writes = plan(before)
            if self.on_plan:
                callback, self.on_plan = self.on_plan, None
                callback()
            if self.rows != before:
                continue
            for w in writes:
                old = self.rows.get(w["path"])
                if w["version"] is not None:
                    assert old and old.version == w["version"]
                if w["exists"] is False:
                    assert old is None
                if "updateMask" not in w:
                    data = w["fields"]
                else:
                    data = {k:v for k,v in old.fields.items() if k not in w["updateMask"]["fieldPaths"]}
                    data.update(w["fields"])
                self.put(tuple(w["path"].split("/")), **data)
            self.plans.append(writes)
            return outcome
        raise AssertionError("contended")

    def public(self):
        return {p for p, row in self.rows.items() if p.startswith("designs/")
                and row.fields.get("status") == "published"}


class VectorAccountVisibilityTest(unittest.TestCase):
    def setUp(self):
        self.db = FakeDB()
        for i, status in enumerate(["published", "draft", "hidden", "published"], start=1):
            self.put(i, status)
        self.db.put(("designs", B + "_1"), ownerUid=B, slot="1", status="published")
        self.db.put(("profiles", A), handle="example-doodle")
        self.db.put(("pointifyPrivateBackups", A), sample="unchanged")

    def put(self, slot, status):
        self.db.put(SLOT(slot), ownerUid=A, slot=str(slot), status=status,
                    pointer={"shape":"ring"}, rating=3)

    def get(self, p):
        return self.db.rows[self.db.path(p)].fields

    def flip(self, hidden, rev=0, uid=A, verified=True):
        return change_visibility(self.db, verified_uid=uid, email_verified=verified,
                                 hidden=hidden, expected_revision=rev)

    def test_visibility_and_roundtrip(self):
        before = copy.deepcopy(self.db.rows)
        self.assertEqual(self.flip(True), {"state":"hidden", "revision":1})
        self.assertEqual(self.db.public(), {"designs/" + B + "_1"})
        self.assertEqual(self.get(SLOT(1))["status"], "hidden")
        self.assertEqual(self.get(SLOT(2))["status"], "draft")
        self.assertEqual(self.get(SLOT(3))["status"], "hidden")
        self.assertNotIn("accountVisibilityHold", self.get(SLOT(3)))
        self.assertEqual(len(self.db.plans[-1]), 4)
        self.assertEqual(self.flip(True, 1), {"state":"hidden", "revision":1})
        self.assertEqual(len(self.db.plans[-1]), 0)
        self.assertEqual(self.flip(False, 1), {"state":"visible", "revision":2})
        for path, row in before.items():
            self.assertEqual(self.db.rows[path].fields, row.fields)

    def test_removed_recreated_and_explicitly_suppressed_rows_are_not_resurrected(self):
        self.flip(True)
        self.db.rows.pop(self.db.path(SLOT(1)))
        self.put(1, "hidden")
        self.assertTrue(suppress_held_design(self.db, verified_uid=A, email_verified=True, slot=4))
        self.assertFalse(suppress_held_design(self.db, verified_uid=A, email_verified=True, slot=4))
        self.flip(False, 1)
        self.assertEqual(self.get(SLOT(1))["status"], "hidden")
        self.assertEqual(self.get(SLOT(4))["status"], "hidden")

    def test_racing_publish_is_seen_by_serializable_hold(self):
        self.db.on_plan = lambda: self.put(2, "published")
        self.flip(True)
        self.assertEqual(self.get(SLOT(2))["status"], "hidden")
        self.assertEqual(self.get(SLOT(2))["accountVisibilityHold"], 1)
        self.assertNotIn(self.db.path(SLOT(2)), self.db.public())

    def test_stale_toggle_cannot_override_newer_unhide(self):
        self.flip(True)
        self.flip(False, 1)
        with self.assertRaises(VisibilityUnavailable):
            self.flip(True)
        self.assertEqual(self.get(GATE)["state"], "visible")

    def test_legacy_owner_rows_block_entire_transaction(self):
        self.db.put(("designs", "old-record"), ownerUid=A, slot="1", status="published")
        before = copy.deepcopy(self.db.rows)
        with self.assertRaises(VisibilityUnavailable):
            self.flip(True)
        self.assertEqual(self.db.rows, before)

    def test_erasing_and_unverified_accounts_cannot_toggle(self):
        with self.assertRaises(PermissionError):
            self.flip(True, verified=False)
        self.db.put(GATE, state="erasing", revision=1)
        with self.assertRaises(VisibilityUnavailable):
            self.flip(False, 1)
        self.assertEqual(self.get(GATE)["state"], "erasing")

    def test_foreign_slot_data_blocks_writes(self):
        self.db.put(SLOT(2), ownerUid=B, slot="2", status="published")
        with self.assertRaises(VisibilityUnavailable):
            self.flip(True)
        self.assertNotIn(self.db.path(GATE), self.db.rows)

if __name__ == "__main__":
    unittest.main()
