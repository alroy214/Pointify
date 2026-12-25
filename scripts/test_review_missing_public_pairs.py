"""Synthetic-only fixtures for the unmounted reconciliation classifier."""
from copy import deepcopy
import unittest

from review_missing_public_pairs import ReconciliationUnavailable, reconcile


def stem(letter):
    return "cursor-" + letter * 64


def pair(letter, ident):
    return [dict(name=stem(letter)+".png", id=ident, sha256="d"*64, size=100),
            dict(name=stem(letter)+".pointify", id=ident+1, sha256="e"*64, size=80)]


def candidate(letter, kind):
    return dict(type=kind, creatorAlias="a"*32, publicId=letter*32)


def proof(letter, kind, verified=True):
    row = dict(candidate(letter, kind), revision="f"*64,
               status="verified" if verified else "unresolved")
    if verified:
        row.update(stem=stem(letter), pngSha256="d"*64, profileSha256="e"*64, pngSize=100, profileSize=80)
    return row


def fixture():
    native, legacy, expert = "native-regular", "legacy-regular", "expert"
    rows = [candidate("d", expert), candidate("e", expert), candidate("c", legacy),
            candidate("a", native), candidate("b", native), candidate("f", native)]
    d = dict(schema=1, kind="public-candidates", complete=True,
             revision="f"*64, rows=rows, unresolvedCount=1)
    batches = [[proof("d", expert), proof("e", expert)], [proof("c", legacy)],
               [proof("a", native), proof("b", native), proof("f", native, False)]]
    assets = pair("a", 1)+pair("c", 3)+pair("d", 5)[:1]+pair("e", 7)+pair("0", 9)
    next(row for row in assets if row["name"] == stem("e")+".png")["sha256"] = "0"*64
    assets.sort(key=lambda row: row["name"])
    inv = dict(complete=True, main="b"*40, releaseTag="community-cursor-library", releaseId=111,
               assets=assets, ledger=pair("a", 1), browsed=[stem("a")],
               details=[stem("a"), stem("c")], detailPairs=[stem("a"), stem("c")])
    return d, batches, inv


class ReconciliationTest(unittest.TestCase):
    def run_fixture(self, d, batches, inv):
        return reconcile(d, batches, deepcopy(d), inv, deepcopy(inv))

    def test_partial_ledger_old_unlinked_missing_partial_mismatched_and_unresolved(self):
        d, batches, inv = fixture()
        untouched = deepcopy((d, batches, inv))
        result = self.run_fixture(d, batches, inv)
        self.assertFalse(result["authorizesWrites"])
        self.assertEqual(result["unidentifiedCount"], 1)
        by_id = {row["publicId"][0]: row for row in result["rows"]}
        expected = {"a":"already-linked-current", "b":"missing-both", "c":"exact-unlinked",
                    "d":"partial-or-mismatched", "e":"partial-or-mismatched", "f":"unresolved"}
        self.assertEqual({k: v["classification"] for k, v in by_id.items()}, expected)
        self.assertTrue(by_id["a"]["ledgerTracked"])
        self.assertFalse(by_id["c"]["ledgerTracked"])
        self.assertEqual(by_id["c"]["assetIds"], (3, 4))
        self.assertEqual(by_id["b"]["assetIds"], (None, None))
        self.assertEqual(by_id["d"]["assetIds"], (5, None))
        self.assertNotIn("stem", by_id["f"])
        self.assertEqual((d, batches, inv), untouched)
        self.assertNotIn(stem("0"), str(result))

    def test_discovery_alone_cannot_claim_any_assets(self):
        d, _, inv = fixture()
        report = self.run_fixture(d, [], inv)
        self.assertFalse(report["authorizesWrites"])
        self.assertEqual(len(report["rows"]), 6)
        self.assertTrue(all(row["classification"] == "unresolved" and "stem" not in row for row in report["rows"]))

    def test_source_membership_revision_coverage_changes_fail_closed(self):
        d, batches, inv = fixture()
        for change in (lambda x: x.update(revision="0"*64), lambda x: x["rows"].pop(),
                       lambda x: x.update(complete=False), lambda x: x.update(unresolvedCount=2)):
            after = deepcopy(d)
            change(after)
            with self.subTest(after=after), self.assertRaises(ReconciliationUnavailable):
                reconcile(d, batches, after, inv, deepcopy(inv))

    def test_main_release_inventory_or_page_changed_fail_closed(self):
        d, batches, inv = fixture()
        for change in (lambda x: x.update(main="0"*40), lambda x: x.update(releaseId=112),
                       lambda x: x["assets"][0].update(id=999), lambda x: x["browsed"].clear(),
                       lambda x: x.update(complete=False)):
            after = deepcopy(inv)
            change(after)
            with self.subTest(after=after), self.assertRaises(ReconciliationUnavailable):
                reconcile(d, batches, deepcopy(d), inv, after)

    def test_truncated_duplicate_mixed_wrong_revision_or_leaked_private_fields_rejected(self):
        d, batches, inv = fixture()
        mutations = (lambda p: p[0].pop(), lambda p: p[0].append(deepcopy(p[0][0])),
                     lambda p: p[0].append(p[1].pop()), lambda p: p[0][0].update(revision="0"*64),
                     lambda p: p[0][0].update(rawTitle="synthetic"),
                     lambda p: p[0][0].update(publicId="internal-source-key"),
                     lambda p: p[0][0].update(creatorAlias="0"*32),
                     lambda p: p[-1][-1].update(stem=stem("f")))
        for mutation in mutations:
            invalid = deepcopy(batches)
            mutation(invalid)
            with self.subTest(invalid=invalid), self.assertRaises(ReconciliationUnavailable):
                self.run_fixture(d, invalid, inv)

    def test_selected_legacy_and_expert_never_coerced_to_native(self):
        d, batches, inv = fixture()
        by_kind = {(r["publicId"][0], r["type"]) for r in self.run_fixture(d, batches, inv)["rows"]}
        self.assertIn(("c", "legacy-regular"), by_kind)
        self.assertIn(("d", "expert"), by_kind)
        self.assertNotIn(("c", "native-regular"), by_kind)
        bad = deepcopy(batches)
        bad[1][0]["type"] = "native-regular"
        with self.assertRaises(ReconciliationUnavailable):
            self.run_fixture(d, bad, inv)

    def test_invalid_existing_ledger_or_missing_detail_link_is_not_adopted(self):
        d, batches, inv = fixture()
        invalid = deepcopy(inv)
        invalid["ledger"][0]["id"] = 999
        with self.assertRaises(ReconciliationUnavailable):
            self.run_fixture(d, batches, invalid)
        invalid = deepcopy(inv)
        invalid["ledger"].pop()
        with self.assertRaises(ReconciliationUnavailable):
            self.run_fixture(d, batches, invalid)
        broken = deepcopy(inv)
        broken["detailPairs"].remove(stem("c"))
        result = self.run_fixture(d, batches, broken)
        self.assertEqual(next(r["classification"] for r in result["rows"] if r["publicId"] == "c"*32),
                         "partial-or-mismatched")

    def test_missing_pair_with_existing_page_is_not_create_only(self):
        d, batches, inv = fixture()
        inv["details"] = sorted(inv["details"]+[stem("b")])
        result = self.run_fixture(d, batches, inv)
        self.assertEqual(next(r["classification"] for r in result["rows"] if r["publicId"] == "b"*32),
                         "partial-or-mismatched")

    def test_unvetted_candidate_private_fields_and_duplicate_stems_rejected(self):
        d, batches, inv = fixture()
        invalid = deepcopy(d)
        invalid["rows"][0]["sourceId"] = "synthetic-private"
        with self.assertRaises(ReconciliationUnavailable):
            self.run_fixture(invalid, batches, inv)
        invalid = deepcopy(batches)
        invalid[0][1]["stem"] = invalid[0][0]["stem"]
        with self.assertRaises(ReconciliationUnavailable):
            self.run_fixture(d, invalid, inv)


if __name__ == "__main__":
    unittest.main()
