"""Strictly local Firestore fixture tests for the read-only inventory."""
import os
from urllib.request import Request, urlopen
import unittest

from firestore_server import Firestore, Timestamp
from vector_erasure_inventory import DEMO, InventoryUnavailable, inventory_authored_reactions, inventory_roots

A, B = "demo_owner_a", "demo_owner_b"
AT = Timestamp("2026-12-13T03:21:01.123Z")


@unittest.skipUnless(os.environ.get("FIRESTORE_EMULATOR_HOST"), "requires disposable demo Firestore")
class VectorInventoryEmulatorTest(unittest.TestCase):
    def setUp(self):
        self.db = Firestore(DEMO, emulator=True)
        host = os.environ["FIRESTORE_EMULATOR_HOST"]
        with urlopen(Request(f"http://{host}/emulator/v1/projects/{DEMO}/databases/(default)/documents",
                             method="DELETE"), timeout=5):
            pass

    def put(self, path, **fields):
        self.db.request("POST", ":commit", {"writes": [self.db.write(path, fields)]})

    def design(self, uid, slot, *, name=None):
        path = ("designs", name or f"{uid}_{slot}")
        self.put(path, ownerUid=uid, slot=str(slot), status="published", ignoredRender=b"not needed")
        return path

    def read_only(self, fn, **kwargs):
        request = self.db.request
        def guarded(method, suffix, body=None):
            self.assertIn(suffix, (":beginTransaction", ":runQuery", ":batchGet", ":rollback"))
            if suffix == ":beginTransaction":
                self.assertEqual(body, {"options": {"readOnly": {}}})
            elif suffix == ":runQuery":
                self.assertLessEqual(body["structuredQuery"]["limit"], 13)
                self.assertIn("select", body["structuredQuery"])
                if body["structuredQuery"]["from"][0]["collectionId"] == "reactions":
                    self.assertEqual(body["structuredQuery"]["select"], {"fields":[{"fieldPath":"__name__"}]})
            elif suffix == ":batchGet":
                for doc in body["documents"]:
                    if "/reactions/" in doc:
                        self.assertTrue(doc.endswith("/reactions/" + A))
                    elif "/designs/" in doc:
                        self.assertEqual(body["mask"]["fieldPaths"], ["ownerUid", "slot", "status"])
            return request(method, suffix, body)
        self.db.request = guarded
        try:
            return fn(self.db, uid=A, **kwargs)
        finally:
            self.db.request = request

    def test_verified_roots_and_neighbor_are_distinct_from_authored_reaction(self):
        self.put(("profiles", A), handle="lunar_fox_0123", displayName="lunar_fox_0123")
        self.put(("handles", "lunar_fox_0123"), uid=A)
        self.put(("handles", "glow_otter_4321"), uid=B)
        a, b = self.design(A, 1), self.design(B, 1)
        authored = (*b, "reactions", A)
        self.put(authored, emoji="🔥", updatedAt=AT)
        self.put((*a, "reactions", B), emoji="😂", updatedAt=AT)
        roots = self.read_only(inventory_roots)
        self.assertEqual((roots.profile, roots.handles, roots.designs, roots.incomplete),
                         (("profiles", A), (("handles", "lunar_fox_0123"),), (a,), ()))
        first = self.read_only(inventory_authored_reactions, limit=1)
        self.assertEqual(first.authored, ())
        self.assertEqual(first.next_cursor, (*a, "reactions", B))
        second = self.read_only(inventory_authored_reactions, after=first.next_cursor, limit=1)
        self.assertEqual((second.authored, second.incomplete, second.next_cursor), ((authored,), (), None))
        self.assertNotIn(b, roots.designs)

    def test_reciprocal_handle_mismatch_and_unknown_owned_design_are_incomplete(self):
        self.put(("profiles", A), handle="lunar_fox_0123", displayName="lunar_fox_0123")
        self.put(("handles", "lunar_fox_0123"), uid=B)
        self.design(A, 1, name="noncanonical_a")
        self.design(B, 2, name=A + "_2")
        result = self.read_only(inventory_roots)
        self.assertEqual(result.handles, ())
        self.assertEqual(result.designs, ())
        self.assertEqual(set(result.incomplete),
                         {"unmatched_profile_handle", "unknown_owned_design_path",
                          "mixed_canonical_design", "inconsistent_canonical_designs"})

    def test_orphan_and_extra_handle_claim_fields_are_not_a_clean_proof(self):
        self.put(("handles", "lunar_fox_0123"), uid=A, unknownMeta=1)
        self.assertEqual(self.read_only(inventory_roots).incomplete, ("orphan_handle_claim",))
        self.put(("profiles", A), handle="lunar_fox_0123", displayName="lunar_fox_0123")
        self.assertEqual(self.read_only(inventory_roots).incomplete, ("mixed_handle_claim",))
        self.put(("handles", "mint_otter_0321"), uid=A)
        self.assertEqual(self.read_only(inventory_roots).incomplete, ("unmatched_profile_handle",))

    def test_unknown_paths_orphan_parent_and_mixed_reaction_mark_partial(self):
        b = self.design(B, 1)
        self.put((*b, "reactions", A), emoji="🔥", updatedAt=AT, unknownActor=B)
        self.put(("designs", B + "_2", "reactions", A), emoji="🔥", updatedAt=AT)
        self.put(("profiles", B, "reactions", A), emoji="🔥", updatedAt=AT)
        self.put((*b, "reactions", B), emoji="😀", updatedAt=AT)
        answer = self.read_only(inventory_authored_reactions)
        self.assertEqual(answer.authored, ())
        self.assertEqual(set(answer.incomplete),
                         {"unknown_reaction_schema", "unknown_reaction_parent", "unknown_reaction_path"})

    def test_empty_and_invalid_bounds_do_not_produce_data_or_query(self):
        self.assertEqual(self.read_only(inventory_roots).incomplete, ())
        self.assertEqual(self.read_only(inventory_authored_reactions).authored, ())
        for args in ({"limit": 13}, {"limit": True}, {"after": ("profiles", A)},
                     {"after": ("designs", B, "reactions", "bad/id")}):
            with self.subTest(args=args), self.assertRaises(InventoryUnavailable):
                inventory_authored_reactions(self.db, uid=A, **args)


if __name__ == "__main__":
    unittest.main()
