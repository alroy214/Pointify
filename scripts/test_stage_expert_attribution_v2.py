"""Real synthetic source receipts through the unmounted atomic v2 pipeline."""
from copy import deepcopy
from hashlib import sha256
from io import BytesIO
from time import monotonic
from unittest.mock import patch
import json
import unittest

from creator_portfolio_enrollment import _private_owner_path, _alias_path
from firebase_gallery_catalog import Unavailable
from firebase_library_exact_top import review_exact_public_library
from firebase_library_expert_attribution_scope import allows_expert_attribution_extension
from firebase_library_transport_scope import allows_catalog_operation
from firestore_server import Document, Firestore, fields
from stage_expert_attribution_v2 import stage_expert_attribution_v2
from stage_public_cursor_library import stage_cursor_library
from test_firebase_library_exact_top import Store, populated, UID, OWNER, GEN, CREATED, CUTOFF, TX, date

ALIAS = "a" * 32


def fixture():
    source, first, second, _ = populated()
    source.rows.update({
        ("profiles", UID): Document(CREATED, {"handle": "lunar_otter_1234", "displayName": "lunar_otter_1234"}),
        ("config", "expertRecipeQueue"): Document(CREATED, {"enabled": True}),
        _private_owner_path(UID, GEN): Document(CREATED, {"alias": ALIAS, "cursorKey": b"x" * 32}),
        _alias_path(ALIAS): Document(CREATED, {"uid": UID, "generation": GEN}),
    })
    return source, first, second


class RawFixture(Store):
    _read_catalog_creator_extension = Firestore._read_catalog_creator_extension

    def __init__(self, source, *, enabled=True, foreign=False, changed=False, wrong_page=False):
        super().__init__()
        self.rows, self.jobs = deepcopy(source.rows), deepcopy(source.jobs)
        self.catalog_attribution_v2 = enabled
        self._catalog_creator_transaction = None
        self._catalog_creator_read = None
        self.extra = []
        self.foreign, self.changed, self.wrong_page = foreign, changed, wrong_page

    def transact(self, callback, *, read_only):
        assert read_only and self._catalog_creator_transaction is None
        self.read_transactions += 1
        self._catalog_creator_transaction = TX
        try:
            outcome, writes = callback(TX)
            assert writes == []
            return outcome
        finally:
            self._catalog_creator_transaction = None

    def request(self, method, suffix, body):
        assert method == "POST" and body["transaction"] == TX == self._catalog_creator_transaction
        extra = self._catalog_creator_read
        if extra is not None:
            assert extra[:2] == (method, suffix) and extra[2] is body
            assert allows_expert_attribution_extension(method, suffix, body, scope=extra[3], enabled=True)
            self.extra.append((suffix, deepcopy(body)))
        else:
            assert allows_catalog_operation(method, suffix, body)
        if suffix == ":batchGet":
            assert len(body["documents"]) <= 16
            rows = []
            mask = body.get("mask", {}).get("fieldPaths")
            for name in body["documents"]:
                path = tuple(name[len(self.prefix)+1:].split("/"))
                doc = self.rows.get(path)
                if doc is None:
                    rows.append({"readTime": CUTOFF, "missing": name})
                else:
                    data = doc.fields if mask is None else {k:v for k,v in doc.fields.items() if k in mask}
                    rows.append({"readTime": CUTOFF, "found": {"name": name, "updateTime": doc.version,
                                 "fields": fields(data)}})
            if extra is not None and self.foreign and body["documents"][0].endswith("/config/community"):
                rows[0] = {"readTime": CUTOFF, "missing": self.path(("profiles", "other"))}
            return rows
        query = body["structuredQuery"]
        if query["from"][0]["collectionId"] == "expertV2PublicMedia" and query["where"]["fieldFilter"]["field"]["fieldPath"] == "ownerKey":
            assert extra is not None
            after = query.get("startAt", {"values": [{"referenceValue": ""}]})["values"][0]["referenceValue"]
            selection = {x["fieldPath"] for x in query["select"]["fields"]}
            owner_key = query["where"]["fieldFilter"]["value"]["stringValue"]
            assert owner_key == sha256(extra[3].uid.encode("ascii")).hexdigest()
            docs = []
            for path, row in sorted(self.rows.items()):
                if path[0] == "expertV2PublicMedia" and row.fields.get("ownerKey") == owner_key and self.path(path) > after:
                    docs.append({"readTime": CUTOFF, "document": {"name": self.path(path), "createTime": CREATED,
                        "updateTime": date(59) if self.changed else row.version,
                        "fields": fields({k:v for k,v in row.fields.items() if k in selection})}})
            if self.changed:
                # A changed query observation is rejected against the exact
                # media read, even when image bytes are unchanged.
                pass
            if self.wrong_page and docs:
                docs.insert(0, docs[0])
            return docs[:16] or [{"readTime": CUTOFF}]
        return super().request(method, suffix, body)


def stage(raw, source):
    discovery = RawFixture(source, enabled=False)
    return stage_expert_attribution_v2(discovery, cutoff=CUTOFF, enabled=True, clock=lambda: 0,
                                       discovery_factory=lambda: raw)


class AtomicExpertProducerTest(unittest.TestCase):
    def test_real_complete_catalog_to_v2_bundle_and_v1_parity(self):
        source, first, second = fixture()
        raw = RawFixture(source)
        staged = stage(raw, source)
        manifest_bytes, catalog_bytes = staged.encoded()
        manifest, catalog = json.loads(manifest_bytes), json.loads(catalog_bytes)
        self.assertEqual(raw.read_transactions, 1)
        self.assertEqual(set(row["publicationId"] for row in catalog["expertProof"]), {first[1], second[1]})
        self.assertEqual({(row["alias"], row["name"], row["generation"]) for row in catalog["expertProof"]},
                         {(ALIAS, "@lunar_otter_1234", GEN)})
        self.assertEqual(manifest["schema"], 2)
        canonical = json.dumps({"schema":2,"revision":catalog["revision"],"expert":catalog["expertProof"]},
                               sort_keys=True,separators=(",", ":")).encode("ascii")
        self.assertEqual(manifest["expertProofCommitment"], sha256(b"pointify-expert-library-proof-v2\n"+canonical).hexdigest())
        size, parts = staged.bundle()
        self.assertEqual(size, sum(map(len,parts)))
        self.assertEqual(parts[0], b"POINTIFY-LIBRARY/1\n")
        self.assertNotIn(UID.encode(), manifest_bytes+catalog_bytes)
        self.assertNotIn(b"cursorKey", manifest_bytes+catalog_bytes)
        legacy = stage_cursor_library(source, cutoff=CUTOFF, enabled=True, clock=lambda:0)
        self.assertEqual(json.loads(legacy.manifest)["assets"], manifest["assets"])
        self.assertEqual(legacy.catalog(revision=manifest["revision"]), {key:catalog[key] for key in ("regular","expert")})
        self.assertEqual(stage(RawFixture(source), source).manifest_bytes(), manifest_bytes)
        self.assertEqual(raw.rows, source.rows)
        self.assertTrue(raw.extra)
        self.assertIsNone(raw._catalog_creator_transaction)
        self.assertIsNone(raw._catalog_creator_read)

    def test_wrong_enrollment_owner_missing_job_and_changed_or_duplicate_observation(self):
        for mode in ("disabled", "foreign", "changed", "duplicate", "reverse", "missing-job", "deadline"):
            with self.subTest(mode=mode):
                source, first, _ = fixture()
                raw = RawFixture(source, enabled=mode!="disabled", foreign=mode=="foreign",
                                 changed=mode=="changed", wrong_page=mode=="duplicate")
                if mode == "reverse":
                    raw.rows[_alias_path(ALIAS)] = Document(CREATED, {"uid":"OtherOwner", "generation":GEN})
                if mode == "missing-job":
                    raw.jobs.pop(first[1])
                if mode == "deadline":
                    clock = iter((0, 51))
                    with self.assertRaises(Unavailable):
                        stage_expert_attribution_v2(RawFixture(source, enabled=False), cutoff=CUTOFF,
                                                    enabled=True, clock=lambda:next(clock, 51), discovery_factory=lambda:raw)
                else:
                    with self.assertRaises(Unavailable):
                        stage(raw, source)
                self.assertIsNone(raw._catalog_creator_transaction)
                self.assertIsNone(raw._catalog_creator_read)

    def test_mixed_owners_hidden_deleted_and_sixteen_row_continuation(self):
        source, first, _ = fixture()
        original = source.rows[first]
        for index in range(3, 18):
            source.insert_expert(index, date(30), original.fields["payload"])
        hidden = source.insert_expert(18, date(30), original.fields["payload"])
        deleted = source.insert_expert(19, date(30), original.fields["payload"])
        source.rows[hidden] = Document(date(59), source.rows[hidden].fields | {"publicationVisibility": "hidden"})
        source.rows[deleted] = Document(date(59), source.rows[deleted].fields | {"status": "deleted"})
        uid2, alias2 = "SecondSyntheticOwner", "b" * 32
        key2 = sha256(uid2.encode("ascii")).hexdigest()
        job2 = key2 + "-fixture2"
        pub2 = sha256(job2.encode("ascii")).hexdigest()
        source.jobs[pub2] = (job2, {"status":"published", "owner":key2,"publicationId":pub2})
        source.rows.update({
            ("expertV2PrivateReviews", job2): Document(date(30), {"ownerUid":uid2}),
            ("expertV2PublicMedia", pub2): Document(original.version, original.fields | {"ownerKey":key2}),
            ("communityAccountErasureAccountGenerations", uid2): Document(CREATED, {"createdAtMs":GEN}),
            ("profiles", uid2): Document(CREATED, {"handle":"pixel_mouse_1234","displayName":"pixel_mouse_1234"}),
            _private_owner_path(uid2, GEN): Document(CREATED,{"alias":alias2,"cursorKey":b"y"*32}),
            _alias_path(alias2): Document(CREATED,{"uid":uid2,"generation":GEN}),
        })
        raw = RawFixture(source)
        staged = stage(raw, source)
        _, catalog = map(json.loads, staged.encoded())
        proof = {item["publicationId"]:item for item in catalog["expertProof"]}
        self.assertEqual(len(proof), 18)
        self.assertNotIn(hidden[1], proof)
        self.assertNotIn(deleted[1], proof)
        self.assertEqual((proof[pub2]["alias"],proof[pub2]["name"]),(alias2,"@pixel_mouse_1234"))
        self.assertEqual({(row["alias"],row["name"]) for key,row in proof.items() if key!=pub2},
                         {(ALIAS,"@lunar_otter_1234")})
        owner_queries = [body["structuredQuery"] for suffix,body in raw.extra if suffix==":runQuery"]
        for owner, count in ((OWNER,2),(key2,1)):
            selected = [query for query in owner_queries if query["where"]["fieldFilter"]["value"]["stringValue"]==owner]
            self.assertEqual(len(selected),count)
            self.assertNotIn("startAt",selected[0])
            if count==2:
                all_ids=sorted(path[1] for path,row in source.rows.items() if path[0]=="expertV2PublicMedia" and row.fields.get("ownerKey")==owner)
                self.assertEqual(selected[1]["startAt"],{"values":[{"referenceValue":raw.path(("expertV2PublicMedia",all_ids[15]))}],"before":False})
        self.assertEqual(raw.read_transactions,1)
        self.assertEqual(raw.rows,source.rows)

    def test_actual_production_transport_scope_and_rollback_without_io(self):
        from firebase_library_expert_attribution_scope import _DerivedCreatorRead, _batch, _owner_docs, OWNER_MASK
        from firestore_server import FirestoreError
        scope = _DerivedCreatorRead(TX,"1"*64,UID,GEN)
        body = _batch(TX,_owner_docs(UID),OWNER_MASK)
        calls = []
        class Response(BytesIO):
            pass
        def open_fixture(request, *, timeout):
            suffix = request.full_url.rsplit("/documents",1)[1]
            payload = json.loads(request.data)
            calls.append((suffix,payload))
            self.assertGreater(timeout,0)
            if suffix == ":beginTransaction":
                self.assertEqual(payload,{"options":{"readOnly":{}}})
                value={"transaction":TX}
            elif suffix == ":batchGet":
                self.assertEqual(payload,body)
                value=[{"readTime":CUTOFF,"missing":name} for name in body["documents"]]
            elif suffix == ":rollback":
                self.assertEqual(payload,{"transaction":TX})
                value={}
            else:
                raise AssertionError("unapproved fixture transport request")
            return Response(json.dumps(value).encode("ascii"))
        for fail in (False,True):
            with self.subTest(fail=fail), patch("firestore_server.urlopen",side_effect=open_fixture):
                db=Firestore("pointify-community-preview",oauth_token=lambda:"fixture-token",read_deadline=monotonic()+10,
                             catalog_snapshot=True,catalog_attribution_v2=True)
                calls.clear()
                with self.assertRaises(FirestoreError):
                    db._read_catalog_creator_extension("POST",":batchGet",body,scope)
                self.assertEqual(calls,[])
                def read(tx):
                    self.assertEqual(tx,TX)
                    with self.assertRaises(FirestoreError):
                        db.request("POST",":batchGet",body)
                    with self.assertRaises(FirestoreError):
                        db._read_catalog_creator_extension("POST",":batchGet",dict(body,transaction="Other"),scope)
                    rows=db._read_catalog_creator_extension("POST",":batchGet",body,scope)
                    self.assertEqual(len(rows),10)
                    self.assertIsNone(db._catalog_creator_read)
                    if fail:
                        raise Unavailable()
                    return "done",[]
                if fail:
                    with self.assertRaises(Unavailable):
                        db.transact(read,read_only=True)
                else:
                    self.assertEqual(db.transact(read,read_only=True),"done")
                self.assertEqual([suffix for suffix,_ in calls],[":beginTransaction",":batchGet",":rollback"])
                self.assertIsNone(db._catalog_creator_transaction)
                self.assertIsNone(db._catalog_creator_read)

    def test_disabled_and_wrong_transaction_never_enter_extension(self):
        source, _, _ = fixture()
        raw = RawFixture(source)
        from firebase_library_expert_attribution_scope import _DerivedCreatorRead, _batch, _owner_docs, OWNER_MASK
        from firestore_server import FirestoreError
        scope = _DerivedCreatorRead(TX, "1"*64, UID, GEN)
        with self.assertRaises(FirestoreError):
            raw._read_catalog_creator_extension("POST", ":batchGet", _batch(TX,_owner_docs(UID),OWNER_MASK), scope)
        self.assertEqual(raw.extra, [])

if __name__ == "__main__":
    unittest.main()
