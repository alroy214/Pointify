"""No external database. Only fixture setup writes inside the disposable demo."""
import os
from urllib.request import Request, urlopen
import unittest

from firestore_server import Firestore
from vector_star_orphan_census import CensusIncomplete, DEMO, Finding, census_page

A, B, C = "fixture_a", "fixture_b", "fixture_other"
P1, P2, P3 = ("designs", B+"_1"), ("designs", B+"_2"), ("designs", B+"_3")


@unittest.skipUnless(os.getenv("FIRESTORE_EMULATOR_HOST"), "requires local Firestore demo")
class VectorStarOrphanCensusEmulatorTest(unittest.TestCase):
    def setUp(self):
        self.db = Firestore(DEMO, emulator=True)
        host = os.environ["FIRESTORE_EMULATOR_HOST"]
        with urlopen(Request(f"http://{host}/emulator/v1/projects/{DEMO}/databases/(default)/documents",
                             method="DELETE"), timeout=5):
            pass

    def put(self, path, **fields):
        self.db.request("POST", ":commit", {"writes":[self.db.write(path, fields)]})

    def vector(self, path, slot=1, owner=B, **other):
        self.put(path, **(dict(ownerUid=owner, slot=str(slot), status="published") | other))

    def scan(self, **kwargs):
        request = self.db.request
        def guarded(method, suffix, body=None):
            assert suffix != ":commit" and method != "DELETE"
            if method == "GET":
                assert suffix.startswith("/designs?") and "showMissing=true" in suffix
                assert "mask.fieldPaths" in suffix
            elif suffix == ":beginTransaction":
                assert body == {"options":{"readOnly":{}}}
            elif suffix == ":batchGet":
                assert all(path.endswith("/stars/"+A) for path in body["documents"])
                assert body["mask"] == {"fieldPaths":["createdAt"]}
            elif suffix.endswith(":listCollectionIds"):
                assert suffix.startswith("/designs/")
                assert suffix.endswith("/stars/"+A+":listCollectionIds")
                assert body == {"pageSize":1}
            else:
                assert suffix == ":rollback"
            return request(method, suffix, body)
        self.db.request = guarded
        try:
            return census_page(self.db, uid=A, **kwargs)
        finally:
            self.db.request = request

    def test_finds_orphan_under_missing_subject_star_without_reading_neighbor_star_content(self):
        self.vector(P1)
        subject = (*P1,"stars",A)
        self.put((*subject,"legacy","child"), sentinel="synthetic only")
        self.put((*P1,"stars",C,"neighbor_private","untouched"), payload=b"not read")
        result = self.scan()
        self.assertEqual(result.findings, (Finding(subject,"orphan_under_missing_star","neighbor"),))
        self.assertEqual(result.scanned, 1)
        self.assertIsNone(result.next_cursor)
        # Existing star is distinguishable, and descendants are never declared safe.
        self.put(subject, fixture=True)
        self.assertEqual(self.scan().findings, (Finding(subject,"descendants_under_star","neighbor"),))

    def test_abstract_missing_parent_not_attributed_even_with_canonical_id_and_deeper_orphan(self):
        missing_root = ("designs", A+"_3")
        star = (*missing_root,"stars",A)
        self.put((*star,"legacy","absent","nested","actual"), marker=True)
        finding = self.scan().findings
        self.assertEqual(finding, (Finding(missing_root,"missing_vector_parent","unknown"),
                                   Finding(star,"orphan_under_missing_star","unknown")))

    def test_pagination_keeps_missing_roots_and_report_distinct_owner_scope(self):
        subject_root = ("designs", A+"_1")
        self.vector(subject_root, owner=A)
        self.put((*subject_root,"stars",A,"legacy","one"), test=True)
        self.vector(P1)
        self.put((*P2,"stars",A,"legacy","two"), test=True)
        self.vector(P3, slot=3)
        cursor = None
        findings, counts, tokens = [], [], set()
        for _ in range(6):
            page = self.scan(after=cursor, limit=1)
            findings.extend(page.findings)
            counts.append(page.scanned)
            cursor = page.next_cursor
            if cursor is None:
                break
            self.assertNotIn(cursor,tokens)
            tokens.add(cursor)
        self.assertIsNone(cursor)
        self.assertEqual(counts,[1,1,1,1,0])
        self.assertEqual(len(tokens), 4)
        self.assertEqual(findings,[Finding((*subject_root,"stars",A),"orphan_under_missing_star","subject"),
                                   Finding(P2,"missing_vector_parent","unknown"),
                                   Finding((*P2,"stars",A),"orphan_under_missing_star","unknown")])

    def test_unknown_path_or_mixed_owner_is_not_attributed(self):
        self.vector(("designs","legacy"), slot=1)
        self.vector(P1, owner=C)
        self.put((*P1,"stars",A,"legacy","child"), fake=True)
        findings = self.scan().findings
        self.assertCountEqual(findings, (Finding(("designs",),"unsupported_vector_path","unknown"),
                                         Finding(P1,"mixed_vector_parent","unknown")))

    def test_returns_incomplete_for_unsupported_cursor_transport_or_false_pagination(self):
        for args in ({"limit":9},{"limit":True},{"after":"scope/&override"}):
            with self.subTest(args=args), self.assertRaises(CensusIncomplete):
                census_page(self.db,uid=A,**args)
        request = self.db.request
        self.db.request = lambda *args: {"documents": [], "nextPageToken":"repeat"}
        try:
            with self.assertRaises(CensusIncomplete):
                census_page(self.db,uid=A,after="repeat")
        finally:
            self.db.request=request
        before = self.db.url
        self.db.url = "https://invalid.example.test"
        try:
            with self.assertRaises(CensusIncomplete):
                census_page(self.db,uid=A)
        finally:
            self.db.url=before


if __name__ == "__main__":
    unittest.main()
