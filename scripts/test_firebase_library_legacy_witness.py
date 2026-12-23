"""Legacy visible Regular current-state proofs, synthetic and without network."""
from email.message import Message
from hashlib import sha256
from io import BytesIO
import json
from unittest import TestCase
from unittest.mock import Mock, patch
from urllib.parse import parse_qs, urlsplit

from firebase_gallery_catalog import Unavailable
from firebase_library_exact_top import review_exact_public_top_three
from firebase_library_legacy_witness import read_legacy_public_regular_witness, read_public_legacy_vector
from firebase_library_source_snapshot import COLLECTIONS, PREFIX
from firebase_library_transport_scope import allows_catalog_operation
from firestore_server import Document, Timestamp, fields, native_erasure_operation_path
from stage_public_cursor_library import stage_cursor_library
from test_firebase_library_exact_top import CREATED, CUTOFF, TX, UID, Store, date, image


class LegacyStore(Store):
    def request(self, method, suffix, body):
        if suffix == ":batchGet":
            assert method == "POST" and body["transaction"] == TX
            name, = body["documents"]
            return [{"found": self.public(name.rsplit("/", 1)[-1]), "readTime": CUTOFF}]
        return super().request(method, suffix, body)

    def put_legacy(self, slot, dated):
        ident = UID + "_" + str(slot)
        self.rows[("designs", ident)] = Document(date(15 + slot), {
            "status": "published", "ownerUid": UID, "hasImage": False, "version": 1,
            "pointer": {"shape": "Arrow", "fill": -1, "outline": -16777216, "size": 24,
                        "stroke": 1, "opacity": .9, "x": .25, "y": .3},
        } | ({"publishedAt": Timestamp(date(12))} if dated else {}))
        return ident

    def public(self, ident):
        row = self.rows[("designs", ident)]
        return {
            "name": self.path(("designs", ident)), "fields": fields(row.fields),
            "createTime": CREATED, "updateTime": row.version,
        }


def asset(_db, _tx, witness):
    png = image(100, 4)
    published = date(12).replace("Z", ".000000000Z") if witness.published_at is not None else None
    return {
        "visibility": "current",
        "descriptor": {"kind": "vector", "caption": "Vector", "publishedAt": published,
                       "stem": "cursor-" + sha256(witness.source_id.encode()).hexdigest()},
        "png": png, "pngSha256": sha256(png).hexdigest(),
        "profile": witness.profile, "profileSha256": witness.profile_sha256,
    }


class LegacyWitnessTest(TestCase):
    def setUp(self):
        self.db = LegacyStore()
        self.db.rows.pop(("communityAccountErasureAccountGenerations", UID))
        self.undated = self.db.put_legacy(1, False)
        self.dated = self.db.put_legacy(2, True)

    def stage(self, guest_read=None, stored=asset):
        return stage_cursor_library(
            self.db, cutoff=CUTOFF, enabled=True, clock=lambda: 0, read_legacy_assets=stored,
            guest_read=self.db.public if guest_read is None else guest_read,
        )

    def test_full_library_keeps_exact_dated_and_null_never_enrolls_and_rechecks(self):
        guest = Mock(side_effect=self.db.public)
        staged = self.stage(guest)
        manifest = json.loads(staged.manifest)
        catalog = staged.catalog(revision=manifest["revision"])
        self.assertEqual([date(12).replace("Z", ".000000000Z"), None],
                         [p["row"]["publishedAt"] for p in catalog["regular"]["rows"]])
        self.assertEqual([], catalog["expert"]["rows"])
        self.assertNotIn(UID.encode(), staged.manifest)
        self.assertEqual(4, guest.call_count)
        self.assertEqual(1, self.db.read_transactions)
        with self.assertRaises(Unavailable):
            review_exact_public_top_three(self.db, cutoff=CUTOFF, enabled=True, clock=lambda: 0)

    def test_direct_id_binding_guest_mismatch_and_retirement_fail_closed(self):
        witness = read_legacy_public_regular_witness(self.db, TX, self.undated, guest_read=self.db.public)
        self.assertEqual(self.undated, witness.source_id)
        self.assertIsNone(witness.published_at)
        for alter in (
            {"updateTime": date(59)}, {"createTime": date(1)}, {"name": PREFIX + "/designs/Other_1"},
            {"fields": fields(self.db.rows[("designs", self.undated)].fields | {"status": "hidden"})},
        ):
            with self.assertRaises(Unavailable):
                read_legacy_public_regular_witness(
                    self.db, TX, self.undated, guest_read=lambda ident: self.db.public(ident) | alter,
                )
        count = 0

        def during(ident):
            nonlocal count
            count += 1
            if count > 2:
                raise Unavailable()
            return self.db.public(ident)

        with self.assertRaises(Unavailable):
            self.stage(during)

    def test_hidden_and_erasure_excluded_before_network_modern_never_falls_back(self):
        guest = Mock(side_effect=AssertionError("guest must not be consulted"))
        self.db.rows[("communityVectorOwnerVisibility", UID)] = Document(date(48), {"state": "hidden"})
        staged = self.stage(guest)
        self.assertEqual([], json.loads(staged.manifest)["assets"])
        self.db.rows.pop(("communityVectorOwnerVisibility", UID))
        collection, key = native_erasure_operation_path(UID)
        self.db.rows[(collection, key.upper())] = Document(date(49), {"state": "requested"})
        self.assertEqual([], json.loads(self.stage(guest).manifest)["assets"])
        self.db.rows.pop((collection, key.upper()))
        self.db.rows[("regularGalleryHeads", self.undated)] = Document(date(49), {"schema": 1})
        with self.assertRaises(Unavailable):
            self.stage(guest)
        guest.assert_not_called()

    def test_exact_regular_title_projection_reuses_existing_public_read_scope(self):
        name = PREFIX + "/designs/" + self.undated
        fields = list(COLLECTIONS["designs"][1])
        self.assertIn("title", fields)
        query = {"transaction": TX, "documents": [name], "mask": {"fieldPaths": fields}}
        self.assertTrue(allows_catalog_operation("POST", ":batchGet", query))
        for invalid in (
            query | {"documents": [PREFIX + "/expertV2PublicMedia/" + "a" * 64]},
            query | {"documents": [name, PREFIX + "/designs/" + self.dated]},
            query | {"documents": [PREFIX + "/designs/" + UID + "_11"]},
            query | {"documents": [PREFIX + "/other/" + self.undated]},
            query | {"mask": {"fieldPaths": ["title"]}},
            query | {"mask": {"fieldPaths": fields + ["state"]}},
        ):
            self.assertFalse(allows_catalog_operation("POST", ":batchGet", invalid))
        self.assertFalse(allows_catalog_operation("POST", ":commit", query))
        self.assertFalse(allows_catalog_operation("GET", ":batchGet", query))

    def test_visibility_denials_emit_fixed_stage_without_changing_proof(self):
        reasons = ("legacy-guest-missing", "legacy-guest-mismatch", "legacy-guest-unavailable",
                   "legacy-current-proof", "current-vector", "current-owner-gate", "current-generation")
        for reason in reasons:
            with self.subTest(reason=reason):
                self.setUp()
                guest = Mock(side_effect=self.db.public)
                if reason == "legacy-guest-missing":
                    guest = Mock(return_value=None)
                if reason == "legacy-guest-mismatch":
                    guest = Mock(side_effect=lambda ident: self.db.public(ident) | {"updateTime": date(59)})
                if reason == "legacy-guest-unavailable":
                    guest = Mock(side_effect=Unavailable())
                if reason == "legacy-current-proof":
                    stable = sha256(("pointify-regular-private-slot-v1\n" + self.undated).encode()).hexdigest()
                    self.db.rows[("regularGalleryStableSlots", stable)] = Document(date(49), {})
                if reason.startswith("current-"):
                    self.db.rows[("regularGalleryHeads", self.undated)] = Document(date(49), {"schema": 1})
                    row = self.db.rows[("designs", self.undated)]
                    if reason == "current-vector":
                        self.db.rows[("designs", self.undated)] = Document(row.version, row.fields | {"hasImage": True})
                    if reason == "current-generation":
                        self.db.rows[("communityAccountErasureAccountGenerations", UID)] = Document(
                            date(49), {"createdAtMs": 1767225601000},
                        )
                with self.assertLogs("gunicorn.error", level="WARNING") as logs:
                    with self.assertRaises(Unavailable):
                        self.stage(guest)
                self.assertEqual(["WARNING:gunicorn.error:regular-visibility-proof phase=" + reason], logs.output)
                self.assertEqual(1, self.db.read_transactions)
                if reason.startswith("current-") or reason == "legacy-current-proof":
                    guest.assert_not_called()
                else:
                    guest.assert_called_once()

    def test_incomplete_link_batch_remains_unavailable(self):
        from firebase_library_visibility_review import _catalog_regular_links
        from firebase_library_source_snapshot import _scan

        rows = _scan(self.db, TX, "designs", lambda: None)
        with patch.object(self.db, "read", return_value=()) as read:
            with self.assertLogs("gunicorn.error", level="WARNING") as logs:
                with self.assertRaises(Unavailable):
                    _catalog_regular_links(self.db, TX, rows, lambda: None)
            read.assert_called_once()
        self.assertEqual(["WARNING:gunicorn.error:regular-visibility-proof phase=legacy-link-batch"], logs.output)

    def test_sidecar_read_scope_accepts_only_bounded_homogeneous_opaque_documents(self):
        exact = PREFIX + "/regularGalleryLegacyDerived/" + "a" * 64
        query = {"transaction": TX, "documents": [exact]}
        self.assertTrue(allows_catalog_operation("POST", ":batchGet", query))
        distinct = [exact[:-64] + item * 64 for item in "abcd"]
        self.assertTrue(allows_catalog_operation("POST", ":batchGet", query | {"documents": distinct[:3]}))
        self.assertFalse(allows_catalog_operation("POST", ":batchGet", query | {"documents": distinct}))
        mixed = [exact, PREFIX + "/designs/" + self.undated]
        self.assertFalse(allows_catalog_operation("POST", ":batchGet", query | {"documents": mixed}))
        self.assertFalse(allows_catalog_operation("POST", ":commit", query))
        self.assertFalse(allows_catalog_operation("GET", ":batchGet", query))
        self.assertFalse(allows_catalog_operation("POST", ":batchGet", query | {"documents": [exact, exact]}))
        self.assertFalse(allows_catalog_operation("POST", ":batchGet", query | {"mask": {"fieldPaths": ["state"]}}))
        self.assertFalse(allows_catalog_operation("POST", ":batchGet", query | {"documents": [exact + "/x"]}))
        self.assertFalse(allows_catalog_operation("POST", ":runQuery", query))

    def test_complete_library_loads_all_legacy_sidecars_once_and_keeps_guest_rechecks(self):
        guest = Mock(side_effect=self.db.public)
        batch = Mock(side_effect=lambda db, tx, witnesses: tuple(asset(db, tx, item) for item in witnesses))
        staged = stage_cursor_library(self.db, cutoff=CUTOFF, enabled=True, clock=lambda: 0,
                                      read_legacy_asset_batch=batch, guest_read=guest)
        _, tx, witnesses = batch.call_args.args
        self.assertEqual(TX, tx)
        self.assertEqual({self.dated, self.undated}, {row.source_id for row in witnesses})
        batch.assert_called_once()
        self.assertEqual(4, guest.call_count)
        self.assertEqual(4, len(json.loads(staged.manifest)["assets"]))

    def test_guest_transport_consumes_existing_shared_budget_before_open(self):
        from firestore_server import gallery_deadline_scope
        with patch("firebase_library_legacy_witness.monotonic", return_value=100), \
                patch("firebase_library_legacy_witness.build_opener") as builder:
            builder.return_value.open.side_effect = OSError("synthetic transport")
            with gallery_deadline_scope(102), self.assertRaises(Unavailable):
                read_public_legacy_vector(self.undated)
            self.assertEqual(2, builder.return_value.open.call_args.kwargs["timeout"])
            builder.reset_mock()
            with gallery_deadline_scope(100), self.assertRaises(Unavailable):
                read_public_legacy_vector(self.undated)
            builder.assert_not_called()

    def test_guest_transport_fixed_no_secret_query_or_redirect(self):
        class Response(BytesIO):
            status = 200

            def geturl(self):
                return self.url

        body = json.dumps(self.db.public(self.undated)).encode()
        response = Response(body)
        response.headers = Message()
        response.headers["Content-Type"] = "application/json"
        response.headers["Content-Length"] = str(len(body))

        def launch(request, timeout):
            self.assertEqual(4, timeout)
            self.assertEqual("GET", request.get_method())
            self.assertFalse(request.has_header("Authorization"))
            self.assertIsNone(request.data)
            url = urlsplit(request.full_url)
            self.assertEqual(("https", "firestore.googleapis.com", "/v1/" + PREFIX + "/designs/" + self.undated),
                             (url.scheme, url.netloc, url.path))
            self.assertEqual({"mask.fieldPaths": list(COLLECTIONS["designs"][1])}, parse_qs(url.query))
            response.url = request.full_url
            return response

        with patch("firebase_library_legacy_witness.build_opener") as builder:
            builder.return_value.open.side_effect = launch
            self.assertEqual(self.db.public(self.undated), read_public_legacy_vector(self.undated))
            with self.assertRaises(Unavailable):
                read_public_legacy_vector("../config/community")
            builder.assert_called_once()
