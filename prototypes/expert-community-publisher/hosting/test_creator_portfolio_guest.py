"""Existing verified publishers and mounted creator reader, with synthetic Firestore."""
from hashlib import sha256
import json
import os
from types import SimpleNamespace
from unittest.mock import patch
import unittest

from creator_portfolio_guest import Unavailable, ROUTE_PREFIX, _read_creator_regular_assets, make_creator_guest_wsgi, read_creator_page
from firestore_server import Document, Timestamp, fields, native_erasure_operation_path
from render_wsgi import _CREATOR_GUEST_RUNTIME, _PREVIEW_RENDER, create_app, create_render_wsgi
from test_regular_gallery_delivery import AT, CREATED, UID, SharedCreatorPublicationTest, fixture_render, invoke


class GuestCreatorReaderTest(unittest.TestCase):
    def test_no_argument_creator_startup_requires_exact_preview_service_and_flag(self):
        for preview, environment, expected in (
            (True, _PREVIEW_RENDER, False),
            (True, _PREVIEW_RENDER | {_CREATOR_GUEST_RUNTIME: "1"}, True),
            (True, _PREVIEW_RENDER | {_CREATOR_GUEST_RUNTIME: "01"}, False),
            (True, _PREVIEW_RENDER | {_CREATOR_GUEST_RUNTIME: "1", "RENDER_SERVICE_ID": "other"}, False),
            (False, _PREVIEW_RENDER | {_CREATOR_GUEST_RUNTIME: "1"}, False),
        ):
            with (
                self.subTest(preview=preview, environment=environment),
                patch.dict(os.environ, environment, clear=True),
                patch("render_wsgi.enabled", return_value=preview),
                patch("render_wsgi.staged_worker"),
                patch("creator_portfolio_guest.make_creator_guest_wsgi") as mount,
            ):
                self.assertTrue(callable(create_app()))
                self.assertEqual(expected, mount.called)

    def test_expert_source_alias_mount_requires_separate_explicit_preview_opt_in(self):
        from render_wsgi import _EXPERT_CREATOR_SOURCE_ALIAS
        both = {_CREATOR_GUEST_RUNTIME: "1", _EXPERT_CREATOR_SOURCE_ALIAS: "1"}
        for preview, environment, expected_mount, expected_alias in (
            (True, _PREVIEW_RENDER, False, False),
            (True, _PREVIEW_RENDER | {_CREATOR_GUEST_RUNTIME: "1"}, True, False),
            (True, _PREVIEW_RENDER | {_EXPERT_CREATOR_SOURCE_ALIAS: "1"}, False, False),
            (True, _PREVIEW_RENDER | both, True, True),
            (True, _PREVIEW_RENDER | both | {_EXPERT_CREATOR_SOURCE_ALIAS: "01"}, True, False),
            (True, _PREVIEW_RENDER | both | {"RENDER_SERVICE_ID": "other"}, False, False),
            (False, _PREVIEW_RENDER | both, False, False),
        ):
            with (
                self.subTest(preview=preview, expected_alias=expected_alias),
                patch.dict(os.environ, environment, clear=True),
                patch("render_wsgi.enabled", return_value=preview),
                patch("render_wsgi.staged_worker"),
                patch("creator_portfolio_guest.make_creator_guest_wsgi") as mount,
            ):
                self.assertTrue(callable(create_app()))
                self.assertEqual(expected_mount, mount.called)
                if expected_mount:
                    self.assertIs(mount.call_args.kwargs["enable_source_alias"], expected_alias)

    def test_expert_source_alias_uses_exact_current_real_fixture_and_no_writes(self):
        db, alias, disabled_app = self.fixture()
        owner = sha256(UID.encode("ascii")).hexdigest()
        (path, row), = [(key, value) for key, value in db.rows.items()
                        if key[0] == "expertV2PublicMedia" and value.fields.get("ownerKey") == owner]
        publication, image_digest = path[1], row.fields["sha256"]
        suffix = "expert/" + publication + "/" + image_digest
        self.assertEqual(self.json(disabled_app, "source", suffix), ("404 Not Found", {"status": "not_found"}))
        reader = make_creator_guest_wsgi(lambda: db, enable_source_alias=True)
        app = create_render_wsgi(lambda *_: [], creator_guest=reader)
        original = dict(db.rows)
        with patch.object(db, "transact", wraps=db.transact) as transactions:
            status, headers, raw = self.get(app, "source", suffix)
            self.assertEqual(status, "200 OK")
            self.assertEqual(headers["Cache-Control"], "no-store")
            self.assertEqual(json.loads(raw), {"publicationId": publication, "sha256": image_digest,
                                               "alias": alias, "name": "@lunar_otter_1234"})
            transactions.assert_called_once()
            self.assertIs(transactions.call_args.kwargs.get("read_only"), True)
        self.assertEqual(db.rows, original)
        self.assertNotIn(UID, raw.decode("ascii"))
        self.assertNotIn("cursorKey", raw.decode("ascii"))
        for altered in ({"status": "hidden"}, {"publicationVisibility": "hidden"}, {"sha256": "f" * 64}):
            with self.subTest(altered=altered):
                db.rows[path] = Document(row.version, row.fields | altered)
                self.assertEqual(self.json(app, "source", suffix), ("404 Not Found", {"status": "not_found"}))
        db.rows[path] = row
        self.assertEqual(self.json(app, "source", "expert/" + publication + "/" + "f" * 64)[0], "404 Not Found")
        self.assertEqual(self.json(app, "source", "expert/" + "f" * 64 + "/" + image_digest)[0], "404 Not Found")
        self.assertEqual(self.get(app, "source", suffix, method="POST")[0], "404 Not Found")
        self.assertEqual(self.get(app, "source", suffix, query="owner=" + UID)[0], "404 Not Found")
        reverse = ("creatorPortfolioAliasEnrollments", alias)
        binding = db.rows.pop(reverse)
        self.assertEqual(self.json(app, "source", suffix)[0], "404 Not Found")
        db.rows[reverse] = Document(binding.version, binding.fields | {"uid": "NotOwner"})
        self.assertEqual(self.json(app, "source", suffix)[0], "404 Not Found")
        db.rows[reverse] = binding
        generation = ("communityAccountErasureAccountGenerations", UID)
        original_generation = db.rows[generation]
        db.rows[generation] = Document(AT, {"createdAtMs": 1740000000001})
        self.assertEqual(self.json(app, "source", suffix)[0], "404 Not Found")
        db.rows[generation] = original_generation
        hidden = ("communityAccountVisibility", owner)
        db.rows[hidden] = Document(AT, {"state": "hidden"})
        self.assertEqual(self.json(app, "source", suffix)[0], "404 Not Found")
        db.rows.clear()
        db.rows.update(original)
        # Attribution proves the selected source only. The complete profile
        # still requires all sibling inventory and fails on unrelated errors.
        with (patch("creator_portfolio_guest._regular", side_effect=TimeoutError("synthetic private detail")) as regular,
              patch("creator_portfolio_guest._scan_expert", side_effect=TimeoutError("synthetic sibling")) as siblings):
            self.assertEqual(self.json(app, "source", suffix), ("200 OK", json.loads(raw)))
            regular.assert_not_called()
            siblings.assert_not_called()
            self.assertEqual(self.json(app, alias, "expert/latest"),
                             ("503 Service Unavailable", {"status": "unavailable"}))
            regular.assert_called_once()
        self.assertEqual(db.rows, original)

    def test_expert_share_proof_is_versioned_exact_and_read_only(self):
        from firebase_gallery_artifacts import profile_artifact
        from firebase_gallery_projection import token
        db, alias, disabled = self.fixture()
        owner = sha256(UID.encode("ascii")).hexdigest()
        (path, row), = [(key, value) for key, value in db.rows.items()
                        if key[0] == "expertV2PublicMedia" and value.fields.get("ownerKey") == owner]
        publication, image_digest = path[1], row.fields["sha256"]
        suffix = "expert/share-v1/" + publication + "/" + image_digest
        legacy = "expert/" + publication + "/" + image_digest
        self.assertEqual(self.json(disabled, "source", suffix)[0], "404 Not Found")
        app = create_render_wsgi(lambda *_: [], creator_guest=make_creator_guest_wsgi(lambda: db, enable_source_alias=True))
        before, commits = dict(db.rows), list(db.commits)
        db.reject_writes = True
        with patch.object(db, "transact", wraps=db.transact) as transactions:
            status, headers, raw = self.get(app, "source", suffix)
            self.assertEqual(status, "200 OK")
            self.assertEqual(headers["Cache-Control"], "no-store")
            transactions.assert_called_once()
            self.assertIs(transactions.call_args.kwargs["read_only"], True)
        proof = json.loads(raw)
        profile_digest = sha256(profile_artifact("expert", row.fields, owner_visible=True)).hexdigest()
        date = row.fields.get("publishedAt")
        opaque = (token("expert", publication, date.value) if date is not None else
                  sha256(("pointify-undated-expert-v1\n" + publication).encode("ascii")).hexdigest())
        stem = "cursor-" + sha256((opaque + image_digest + profile_digest).encode("ascii")).hexdigest()
        self.assertEqual(set(proof), {"schema", "publicationId", "sha256", "alias", "name",
                                      "stem", "profileSha256", "creatorItemId"})
        self.assertEqual((proof["schema"], proof["stem"], proof["profileSha256"]), (1, stem, profile_digest))
        self.assertEqual((proof["alias"], proof["name"]), (alias, "@lunar_otter_1234"))
        self.assertRegex(proof["creatorItemId"], r"^[a-f0-9]{32}$")
        self.assertNotIn(UID, raw.decode("ascii"))
        self.assertEqual(self.json(app, "source", legacy)[1],
                         {"publicationId": publication, "sha256": image_digest,
                          "alias": alias, "name": "@lunar_otter_1234"})
        for changes in ({"status": "hidden"}, {"publicationVisibility": "hidden"}, {"sha256": "f" * 64}):
            db.rows[path] = Document(row.version, row.fields | changes)
            self.assertEqual(self.json(app, "source", suffix)[0], "404 Not Found")
        db.rows[path] = row
        self.assertEqual(self.get(app, "source", suffix, method="POST")[0], "404 Not Found")
        self.assertEqual(self.get(app, "source", suffix, query="owner=" + UID)[0], "404 Not Found")
        self.assertEqual(db.rows, before)
        self.assertEqual(db.commits, commits)

    def test_expert_source_alias_exact_batch_and_authority_fail_closed(self):
        from copy import deepcopy
        db, alias, _ = self.fixture()
        owner = sha256(UID.encode("ascii")).hexdigest()
        (path, row), = [(key, value) for key, value in db.rows.items()
                        if key[0] == "expertV2PublicMedia" and value.fields.get("ownerKey") == owner]
        suffix = "expert/" + path[1] + "/" + row.fields["sha256"]
        app = create_render_wsgi(lambda *_: [], creator_guest=make_creator_guest_wsgi(lambda: db, enable_source_alias=True))
        before, commits = dict(db.rows), list(db.commits)
        db.reject_writes = True
        request = db.request
        with (patch.object(db, "read", wraps=db.read) as reads,
              patch.object(db, "request", wraps=request) as requests):
            code, proof = self.json(app, "source", suffix)
            self.assertEqual(code, "200 OK")
            self.assertEqual(proof["name"], "@lunar_otter_1234")
            self.assertEqual(proof["alias"], alias)
            selected = [call for call in requests.call_args_list if call.args[1] == ":batchGet"]
            self.assertEqual(len(selected), 1)
            self.assertEqual(selected[0].args[2]["documents"], [db.path(path)])
            media = [call for call in reads.call_args_list
                     if any(p[0] == "expertV2PublicMedia" for p in call.args[1:])]
            self.assertEqual(len(media), 1)
            self.assertEqual(media[0].args, ("fixture", path))
            self.assertTrue(media[0].kwargs["require_complete"])
            self.assertFalse(any(p[0] == "designs" or p[0].startswith("regularGallery")
                                 for call in reads.call_args_list for p in call.args[1:]))
            self.assertTrue(all(call.args[2]["structuredQuery"]["from"] != [{"collectionId": "expertV2PublicMedia"}]
                                for call in requests.call_args_list if call.args[1] == ":runQuery"))
        def mutate(change):
            def exact_request(method, endpoint, content):
                response = request(method, endpoint, content)
                return change(deepcopy(response)) if endpoint == ":batchGet" else response
            return exact_request
        for change in (
            lambda rows: rows + rows,
            lambda rows: [{"readTime": AT, "found": rows[0]["found"]}],
            lambda rows: [],
            lambda rows: [{"readTime": AT, "missing": db.path(path)}],
            lambda rows: [{"readTime": AT, "found": rows[0]["found"] | {"name": db.path((path[0], "f" * 64))}}],
            lambda rows: [{"readTime": AT, "found": {k:v for k,v in rows[0]["found"].items() if k != "createTime"}}],
            lambda rows: [{"readTime": AT, "found": rows[0]["found"] | {"createTime": "2000-01-01T00:00:00Z"}}],
            lambda rows: [{"readTime": AT, "found": rows[0]["found"] | {"updateTime": "2026-12-19T00:00:00Z"}}],
        ):
            with patch.object(db, "request", side_effect=mutate(change)):
                self.assertNotEqual(self.json(app, "source", suffix)[0], "200 OK")
        jobs = [p for p, value in before.items() if p[0] == "expertV2TrustedJobs"
                and value.fields.get("publicationId") == path[1]]
        self.assertEqual(len(jobs), 1)
        for target, replacement in (
            (jobs[0], None),
            (("expertV2PrivateReviews", jobs[0][1]), Document(AT, {"ownerUid": "wrong-owner"})),
            (("config", "expertRecipeQueue"), Document(AT, {"enabled": False})),
            (path, Document(row.version, row.fields | {"payload": b"invalid PNG"})),
            (path, Document(row.version, row.fields | {"hotspotX": 2.0})),
            (path, Document(row.version, row.fields | {"publishedAt": Timestamp("2000-01-01T00:00:00Z")})),
        ):
            if replacement is None:
                db.rows.pop(target)
            else:
                db.rows[target] = replacement
            self.assertNotEqual(self.json(app, "source", suffix)[0], "200 OK")
            db.rows.clear()
            db.rows.update(before)
        self.assertEqual(db.rows, before)
        self.assertEqual(db.commits, commits)

    def fixture(self):
        synthetic = SharedCreatorPublicationTest()
        db = synthetic.new_fixture()
        self.assertEqual("200 OK", invoke(db, None, "finalize", creator_enrollment=True)[0])
        synthetic.run_expert(db)
        alias, = [key for name, key in db.rows if name == "creatorPortfolioAliasEnrollments"]

        def request(method, endpoint, content):
            if endpoint == ":batchGet":
                self.assertEqual((method, content["transaction"]), ("POST", "fixture"))
                self.assertEqual(set(content), {"documents", "transaction", "mask"})
                name, = content["documents"]
                selected = content["mask"]["fieldPaths"]
                self.assertEqual(set(selected), {"ownerKey", "status", "publicationVisibility", "publishedAt", "sha256"})
                matches = [(path, row) for path, row in db.rows.items() if db.path(path) == name]
                if not matches:
                    return [{"readTime": AT, "missing": name}]
                (path, row), = matches
                self.assertEqual(path[0], "expertV2PublicMedia")
                return [{"readTime": "2026-12-20T00:00:05Z", "found": {"name": name, "fields": fields({
                    key: value for key, value in row.fields.items() if key in selected
                }), "createTime": CREATED, "updateTime": row.version}}]
            assert (method, endpoint, content["transaction"]) == ("POST", ":runQuery", "fixture")
            query = content["structuredQuery"]
            collection = query["from"][0]["collectionId"]
            filter_ = query["where"]["fieldFilter"]
            field, value = filter_["field"]["fieldPath"], filter_["value"]["stringValue"]
            select = {name["fieldPath"] for name in query["select"]["fields"]}
            result = [
                {"readTime": AT, "document": {"name": db.path(path), "fields": fields({
                    key: field_value for key, field_value in row.fields.items() if key in select
                }), "createTime": CREATED, "updateTime": row.version}}
                for path, row in db.rows.items() if path[0] == collection and row.fields.get(field) == value
            ]
            if "orderBy" in query:
                self.assertEqual(query["orderBy"], [{"field": {"fieldPath": "__name__"}, "direction": "ASCENDING"}])
                result.sort(key=lambda row: row["document"]["name"])
                if "startAt" in query:
                    cursor = query["startAt"]
                    self.assertFalse(cursor["before"])
                    previous, = cursor["values"]
                    result = [row for row in result if row["document"]["name"] > previous["referenceValue"]]
            return result[:query["limit"]] or [{"readTime": AT}]

        db.request = request
        reader = make_creator_guest_wsgi(lambda: db)
        app = create_render_wsgi(lambda *_: [], creator_guest=reader)
        return db, alias, app

    def get(self, app, alias, suffix, *, method="GET", query=""):
        result = []
        raw = b"".join(app(
            {"PATH_INFO": ROUTE_PREFIX + alias + "/" + suffix, "REQUEST_METHOD": method, "QUERY_STRING": query},
            lambda status, headers: result.append((status, headers)),
        ))
        status, headers = result[0]
        return status, dict(headers), raw

    def json(self, app, alias, suffix):
        status, _, raw = self.get(app, alias, suffix)
        return status, json.loads(raw)

    def test_one_real_enrolled_name_regular_and_expert_original_png(self):
        db, alias, app = self.fixture()
        for kind, title in (("regular", "Vector"), ("expert", "Expert")):
            code, data = self.json(app, alias, kind + "/latest")
            self.assertEqual(code, "200 OK")
            self.assertEqual((data["alias"], data["name"], data["kind"]), (alias, "@lunar_otter_1234", kind))
            (item,) = data["items"]
            self.assertEqual(item["title"], title)
            if kind == "expert":
                self.assertIsNone(item["publishedAt"])  # No fabricated date.
            self.assertEqual(set(item), {"id", "kind", "title", "publishedAt", "imageSha256"})
            code, headers, raw = self.get(app, alias, kind + "/" + item["id"] + ".png")
            self.assertEqual((code, headers["Content-Type"], raw), ("200 OK", "image/png", fixture_render()))
            self.assertEqual(sha256(raw).hexdigest(), item["imageSha256"])
            self.assertNotIn(UID, json.dumps(data))
            self.assertNotIn("cursorKey", json.dumps(data))

    def test_regular_list_batches_binding_probes_and_retains_each_native_proof(self):
        db, alias, app = self.fixture()
        source = db.rows[("designs", UID + "_1")]
        second = UID + "_2"
        db.rows[("designs", second)] = Document(source.version, source.fields | {"slot": "2"})
        stable = sha256(("pointify-regular-private-slot-v1\n" + second).encode("ascii")).hexdigest()
        db.rows[("regularGalleryHeads", second)] = Document(AT, {"schema": 1})
        db.rows[("regularGalleryStableSlots", stable)] = Document(AT, {"schema": 1})
        png = fixture_render()
        asset = {"descriptor": {"kind": "vector", "caption": "Vector"},
                 "pngSha256": sha256(png).hexdigest(), "png": png}
        with (
            patch.object(db, "read", wraps=db.read) as reads,
            patch("creator_portfolio_guest.read_current_regular_catalog_assets", return_value=asset) as native,
            patch("creator_portfolio_guest.read_legacy_public_regular_witness") as legacy,
        ):
            code, result = self.json(app, alias, "regular/latest")
            self.assertEqual(code, "200 OK")
            self.assertEqual(len(result["items"]), 2)
            probes = [call for call in reads.call_args_list if call.kwargs.get("mask") == ["schema"]
                      and any(path[0] == "regularGalleryHeads" for path in call.args[1:])]
            self.assertEqual(len(probes), 1)
            self.assertEqual(len(probes[0].args[1:]), 4)
            self.assertTrue(probes[0].kwargs["require_complete"])
            self.assertEqual({call.args[2] for call in native.call_args_list}, {UID + "_1", second})
            self.assertEqual(native.call_count, 2)
            legacy.assert_not_called()

    def test_native_batch_matches_real_sequential_proofs_and_reduces_reads(self):
        from creator_portfolio_guest import _regular_proof
        db, alias, app = self.fixture()
        source = db.rows[("designs", UID + "_1")]
        for slot in (2, 3, 4):
            ident, nonce = UID + "_" + str(slot), f"{slot:064x}"
            head = {"schema": 1, "operationId": nonce, "committedAt": Timestamp(AT)}
            db.rows[("designs", ident)] = Document(source.version, source.fields | {"slot": str(slot)})
            db.rows[("regularGalleryHeads", ident)] = Document(AT, head)
            db.rows[("regularGalleryOperations", nonce)] = Document(AT, head | {"designId": ident, "action": "publish"})
            self.assertEqual(invoke(db, None, "finalize", slot=slot, creator_enrollment=True,
                                    body_override={"candidateNonce": nonce})[0], "200 OK")
        # Construct exactly the committed replacement shape and later source revision.
        # The real reader still checks all original PNG/profile evidence and new bytes.
        from io import BytesIO
        from PIL import Image
        from regular_commit_prepare import _digests
        from regular_firestore_contract import _canonical_regular_profile
        from regular_content_replacement import HEADS, OPERATIONS
        replaced_path = ("designs", UID + "_2")
        replaced = db.rows[replaced_path]
        binding = next(row.fields for path, row in db.rows.items()
                       if path[0] == "regularGalleryStableSlots" and row.fields["designId"] == replaced_path[1])
        revision = "2026-12-20T00:00:10Z"
        updated = replaced.fields | {"updatedAt": Timestamp(revision),
                                     "pointer": replaced.fields["pointer"] | {"size": 25}}
        profile = _canonical_regular_profile(updated)
        frame = Image.open(BytesIO(fixture_render())).copy()
        frame.putpixel((20, 20), (255, 255, 255, 255))
        output = BytesIO()
        frame.save(output, format="PNG")
        png = output.getvalue()
        png_sha, pixels_sha = _digests(png)
        nonce = "a" * 64
        replacement_head = {"schema": 1, "stableId": binding["stableId"],
                            "operationId": nonce, "committedAt": Timestamp(revision)}
        replacement_path = (OPERATIONS, nonce)
        db.rows[replaced_path] = Document(revision, updated)
        db.rows[(HEADS, binding["stableId"])] = Document(revision, replacement_head)
        operation = Document(revision, replacement_head | {
            "incarnation": binding["incarnation"], "generation": binding["authGeneration"],
            "previousVersion": replaced.version, "profile": profile, "profileSha256": sha256(profile).hexdigest(),
            "png": png, "pngSha256": png_sha, "pixelSha256": pixels_sha,
        })
        db.rows[replacement_path] = operation
        before, commits = dict(db.rows), list(db.commits)
        db.reject_writes = True
        def sequential(database, tx, rows, check, note):
            return {index: _regular_proof(database, tx, ident, version, published, note, binding_probe=pair)
                    for index, (ident, version, published, pair) in rows.items()}
        with patch("creator_portfolio_guest._native_regular_proofs", side_effect=sequential), \
                patch.object(db, "read", wraps=db.read) as reads:
            baseline = self.get(app, alias, "regular/latest")
            old_calls = reads.call_count
        with patch.object(db, "read", wraps=db.read) as reads:
            actual = self.get(app, alias, "regular/latest")
            new_calls = reads.call_count
            self.assertTrue(all(len(call.args[1:]) <= 16 and call.kwargs["require_complete"]
                                for call in reads.call_args_list))
        self.assertEqual(actual, baseline)
        self.assertEqual(actual[0], "200 OK")
        self.assertEqual(len(json.loads(actual[2])["items"]), 4)
        self.assertLess(new_calls, old_calls)
        self.assertIn(png_sha, {item["imageSha256"] for item in json.loads(actual[2])["items"]})
        for bad in (None, Document(AT, operation.fields)):
            if bad is None:
                db.rows.pop(replacement_path)
            else:
                db.rows[replacement_path] = bad
            with patch("creator_portfolio_guest._native_regular_proofs", side_effect=sequential):
                denied = self.get(app, alias, "regular/latest")
            self.assertEqual((denied[0], json.loads(denied[2])),
                             ("503 Service Unavailable", {"status": "unavailable"}))
            self.assertEqual(self.get(app, alias, "regular/latest"), denied)
            db.rows[replacement_path] = operation
        for collection in ("regularGalleryCanonicalProfile", "regularGalleryStableReverse", "regularGalleryOperations"):
            path = next(path for path in before if path[0] == collection)
            row = db.rows.pop(path)
            with patch("creator_portfolio_guest._native_regular_proofs", side_effect=sequential):
                denied = self.get(app, alias, "regular/latest")
            self.assertEqual((denied[0], json.loads(denied[2])),
                             ("503 Service Unavailable", {"status": "unavailable"}))
            self.assertEqual(self.get(app, alias, "regular/latest"), denied)
            db.rows[path] = row
        source_path = ("designs", UID + "_2")
        source_row = db.rows[source_path]
        db.rows[source_path] = Document(AT, source_row.fields | {"status": "hidden"})
        with patch("creator_portfolio_guest._native_regular_proofs", side_effect=sequential):
            hidden = self.get(app, alias, "regular/latest")
        self.assertEqual(self.get(app, alias, "regular/latest"), hidden)
        self.assertEqual(len(json.loads(hidden[2])["items"]), 3)
        db.rows[source_path] = source_row
        self.assertEqual(db.rows, before)
        self.assertEqual(db.commits, commits)

        # Compare the exact whole-catalog scheduler to independent sequential canonical proofs.
        from firebase_library_exact_top import _native_regular_rows
        from firebase_library_source_snapshot import COLLECTIONS
        from firebase_library_transport_scope import allows_catalog_operation
        from regular_firestore_contract import read_current_regular_catalog_assets
        from firebase_gallery_catalog import Unavailable
        mask = COLLECTIONS["designs"][1]
        catalog = tuple((ident, SimpleNamespace(version=row.version,
            published_at=row.fields["publishedAt"].value,
            fields={key: row.fields[key] for key in mask if key in row.fields}))
            for (_collection, ident), row in db.rows.items()
            if _collection == "designs" and row.fields.get("status") == "published")
        def sequential_catalog():
            return tuple((ident, read_current_regular_catalog_assets(
                db, "fixture", ident, source_version=row.version,
                published_at=row.published_at, catalog_fields=row.fields,
            )) for ident, row in catalog)
        def batched_catalog():
            return tuple(_native_regular_rows(db, "fixture", catalog, lambda: None))
        with patch.object(db, "read", wraps=db.read) as raw:
            wanted = sequential_catalog()
            count = raw.call_count
        with patch.object(db, "read", wraps=db.read) as raw:
            observed = batched_catalog()
            self.assertLess(raw.call_count, count)
            for call in raw.call_args_list:
                self.assertEqual(call.args[0], "fixture")
                self.assertTrue(call.kwargs["require_complete"])
                self.assertTrue(allows_catalog_operation("POST", ":batchGet", {
                    "transaction": "fixture", "documents": [db.path(p) for p in call.args[1:]],
                }))
        self.assertEqual(observed, wanted)
        self.assertTrue(any(r["pngSha256"] == png_sha for _, r in observed))
        with self.assertRaises(Unavailable):
            tuple(_native_regular_rows(db, "fixture", catalog + catalog[:1], lambda: None))
        for path in (replacement_path, next(p for p in before if p[0] == "regularGalleryCanonicalProfile")):
            row = db.rows.pop(path)
            try:
                with self.assertRaises(Exception) as sequential_error:
                    sequential_catalog()
                with self.assertRaises(type(sequential_error.exception)):
                    batched_catalog()
            finally:
                db.rows[path] = row
        source_path = ("designs", UID + "_2")
        source_row = db.rows[source_path]
        db.rows[source_path] = Document(AT, source_row.fields | {"status": "hidden"})
        try:
            with self.assertRaises(Exception) as sequential_error:
                sequential_catalog()
            with self.assertRaises(type(sequential_error.exception)):
                batched_catalog()
        finally:
            db.rows[source_path] = source_row
        self.assertEqual(db.rows, before)
        self.assertEqual(db.commits, commits)

    def test_native_media_batch_preserves_real_transport_one_mib_cap(self):
        from io import BytesIO
        from time import monotonic
        from creator_portfolio_guest import _NativeReadBatch, _NeedNativeReads
        from firestore_server import Firestore, FirestoreError
        from regular_firestore_contract import MAX_REGULAR_PROFILE_BYTES
        # Synthetic bytes test the actual transport sizing, not PNG semantics.
        body = b"x" * 262_144
        paths = tuple(("regularGalleryCanonicalPng", str(i)) for i in range(3)) + (
            ("regularGalleryCanonicalProfile", "p"), ("regularGalleryReplacementOperations", "r"),
            ("regularGalleryCurrent", "m"),
        )
        db = Firestore("pointify-community-preview", oauth_token=lambda: "fixture-bearer",
                       read_deadline=monotonic() + 20)
        png_row = {"schema": 1, "operationId": "a" * 64, "publicationKey": "b" * 64,
                   "incarnation": "c" * 64, "mime": "image/png", "png": body,
                   "pngSha256": "d" * 64, "pixelSha256": "e" * 64}
        profile_row = {"schema": 1, "operationId": "a" * 64, "mime": "application/json",
                       "profile": b"p" * MAX_REGULAR_PROFILE_BYTES, "profileSha256": "b" * 64}
        values = {db.path(path): png_row if path[0] == "regularGalleryCanonicalPng" else
                  profile_row if path[0] == "regularGalleryCanonicalProfile" else {"schema": 1}
                  for path in paths}
        requests = []
        def urlopen(request, *, timeout):
            self.assertTrue(request.full_url.endswith(":batchGet"))
            params = json.loads(request.data)
            self.assertEqual(params["transaction"], "fixture")
            names = params["documents"]
            requests.append(names)
            return BytesIO(json.dumps([{"readTime": AT, "found": {"name": key, "updateTime": AT,
                                        "fields": fields(values[key])}} for key in names]).encode())
        with patch("firestore_server.urlopen", side_effect=urlopen):
            with self.assertRaises(FirestoreError) as error:
                db.read("fixture", *paths[:3], require_complete=True)
            self.assertEqual(error.exception.code, "READ_CAP")
            requests.clear()
            batch = _NativeReadBatch(db, "fixture", lambda: None)
            with self.assertRaises(_NeedNativeReads):
                batch.read("fixture", *paths, require_complete=True)
            batch.flush()
            rows = batch.read("fixture", *paths, require_complete=True)
        self.assertEqual(5, len(requests))
        self.assertEqual([[db.path(paths[5])], [db.path(path) for path in paths[:2]],
                          [db.path(paths[2])], [db.path(paths[3])], [db.path(paths[4])]], requests)
        self.assertEqual([row.fields for row in rows], [values[db.path(path)] for path in paths])

    def test_native_batch_never_caches_partial_or_cross_transaction_reads(self):
        from creator_portfolio_guest import _NativeReadBatch, _NeedNativeReads
        from firebase_gallery_catalog import Unavailable
        check = lambda: None
        one, two = ("designs", "one"), ("designs", "two")
        row = Document(AT, {"value": "original"})
        db = SimpleNamespace(prefix="fixture", read=lambda *_args, **_kwargs: [row])
        batch = _NativeReadBatch(db, "tx", check)
        with self.assertRaises(_NeedNativeReads):
            batch.read("tx", one, two, require_complete=True)
        with self.assertRaises(Unavailable):
            batch.flush()
        self.assertEqual(batch.cache, {})
        with self.assertRaises(_NeedNativeReads):
            batch.read("tx", one, two, require_complete=True)
        db.read = lambda *_args, **_kwargs: [row, None]
        batch.flush()
        actual, absent = batch.read("tx", one, two, require_complete=True)
        self.assertIsNone(absent)
        actual.fields["value"] = "changed"
        self.assertEqual(batch.read("tx", one, require_complete=True)[0].fields["value"], "original")
        with self.assertRaises(Unavailable):
            batch.read("other", one, require_complete=True)
        with self.assertRaises(Unavailable):
            batch.read("tx", one, mask=["value"], require_complete=True)
        with self.assertRaises(Unavailable):
            batch.read("tx", one, require_complete=False)
        fresh = _NativeReadBatch(db, "tx2", check)
        with self.assertRaises(_NeedNativeReads):
            fresh.read("tx2", one, require_complete=True)
        def expired():
            raise TimeoutError("fixture deadline")
        fresh.check = expired
        with self.assertRaises(TimeoutError):
            fresh.flush()
        self.assertEqual(fresh.cache, {})

    def test_regular_timeout_stages_keep_identifiers_out_of_logs(self):
        for stage in ("slot-batch", "binding-probe", "native-assets", "legacy-assets"):
            with self.subTest(stage=stage):
                db, alias, app = self.fixture()
                original_read = db.read

                def read(tx, *paths, **kwargs):
                    if (stage == "slot-batch" and len(paths) == 10
                            and all(path[0] == "designs" for path in paths)):
                        raise TimeoutError("synthetic-private-detail")
                    if tuple(path[0] for path in paths) == ("regularGalleryHeads", "regularGalleryStableSlots"):
                        if stage == "binding-probe":
                            raise TimeoutError("synthetic-private-detail")
                        if stage == "legacy-assets":
                            return (None, None)
                    return original_read(tx, *paths, **kwargs)

                with (
                    patch.object(db, "read", side_effect=read),
                    patch("creator_portfolio_guest.read_current_regular_catalog_assets",
                          side_effect=TimeoutError("synthetic-private-detail")),
                    patch("creator_portfolio_guest.read_legacy_public_regular_witness",
                          side_effect=TimeoutError("synthetic-private-detail")),
                    self.assertLogs("creator_portfolio_guest", level="WARNING") as logs,
                ):
                    self.assertEqual(self.json(app, alias, "regular/latest"),
                                     ("503 Service Unavailable", {"status": "unavailable"}))
                self.assertEqual(len(logs.output), 1)
                self.assertRegex(logs.output[0], rf"phase=regular-{stage} cause=upstream-timeout elapsedBucketSeconds=\d+$")
                for private in (alias, UID, "synthetic-private-detail"):
                    self.assertNotIn(private, logs.output[0])

    def test_existing_local_deadline_is_distinct_from_transport_timeout(self):
        _, alias, app = self.fixture()
        ticks = iter((0, 20))

        def actual_reader(*args, **kwargs):
            return read_creator_page(*args, clock=lambda: next(ticks), **kwargs)

        with (
            patch("creator_portfolio_guest.read_creator_page", side_effect=actual_reader),
            self.assertLogs("creator_portfolio_guest", level="WARNING") as logs,
        ):
            self.assertEqual(self.json(app, alias, "regular/latest"),
                             ("503 Service Unavailable", {"status": "unavailable"}))
        self.assertEqual(len(logs.output), 1)
        self.assertRegex(logs.output[0], r"phase=regular-slot-batch cause=local-deadline elapsedBucketSeconds=\d+$")
        self.assertNotIn(alias, logs.output[0])
        self.assertNotIn(UID, logs.output[0])

    def test_regular_share_requires_exact_current_selected_portfolio_incarnation(self):
        db, alias, default_app = self.fixture()
        _, data = self.json(default_app, alias, "regular/latest")
        item, = data["items"]
        prefix = "regular/share-v1/" + item["id"] + "/"
        suffix = prefix + item["imageSha256"] + "/" + item["publishedAt"]
        self.assertEqual(self.get(default_app, alias, suffix)[0], "404 Not Found")
        expert_only = create_render_wsgi(lambda *_: [], creator_guest=make_creator_guest_wsgi(lambda: db, enable_source_alias=True))
        self.assertEqual(self.get(expert_only, alias, suffix)[0], "404 Not Found")
        app = create_render_wsgi(lambda *_: [], creator_guest=make_creator_guest_wsgi(lambda: db, enable_regular_share=True))
        rows = dict(db.rows)
        original_read = db.read
        def selected_read(tx, *paths, **kwargs):
            self.assertTrue(all(path[0] != "designs" or path[1] == UID + "_1" for path in paths))
            return original_read(tx, *paths, **kwargs)
        with (
            patch.object(db, "request", side_effect=AssertionError("unrelated Expert query")),
            patch.object(db, "read", side_effect=selected_read),
        ):
            code, headers, raw = self.get(app, alias, suffix)
        self.assertEqual(code, "200 OK")
        self.assertEqual(headers["Cache-Control"], "no-store")
        proof = json.loads(raw)
        self.assertEqual(set(proof), {"schema", "alias", "name", "creatorItemId", "publishedAt", "sha256", "profileSha256", "stem", "revision"})
        self.assertEqual((proof["schema"], proof["alias"], proof["creatorItemId"], proof["publishedAt"], proof["sha256"]),
                         (1, alias, item["id"], item["publishedAt"], item["imageSha256"]))
        self.assertRegex(proof["stem"], r"^cursor-[a-f0-9]{64}$")
        self.assertRegex(proof["profileSha256"], r"^[a-f0-9]{64}$")
        self.assertNotIn(UID.encode(), raw)
        self.assertEqual(rows, db.rows)
        for bad in (prefix + "f" * 64 + "/" + item["publishedAt"],
                    prefix + item["imageSha256"] + "/2025-01-01T00:00:00Z",
                    suffix.replace(item["id"], "f" * 32)):
            self.assertEqual(self.get(app, alias, bad)[0], "404 Not Found")
        self.assertEqual(self.get(app, alias, suffix, method="POST")[0], "404 Not Found")
        self.assertEqual(self.get(app, alias, suffix, query="extra=y")[0], "404 Not Found")
        target = ("designs", UID + "_1")
        row = db.rows[target]
        db.rows[target] = Document(row.version, row.fields | {"status": "hidden"})
        self.assertEqual(self.get(app, alias, suffix)[0], "404 Not Found")

    def test_regular_share_legacy_proof_requires_exact_witness_and_absent_native_bindings(self):
        db, alias, default_app = self.fixture()
        _, data = self.json(default_app, alias, "regular/latest")
        item, = data["items"]
        suffix = "regular/share-v1/" + item["id"] + "/" + item["imageSha256"] + "/" + item["publishedAt"]
        app = create_render_wsgi(lambda *_: [], creator_guest=make_creator_guest_wsgi(lambda: db, enable_regular_share=True))
        ident = UID + "_1"
        source = db.rows[("designs", ident)]
        stable = sha256(("pointify-regular-private-slot-v1\n" + ident).encode("ascii")).hexdigest()
        head = db.rows.pop(("regularGalleryHeads", ident))
        slot = db.rows.pop(("regularGalleryStableSlots", stable))
        witness = SimpleNamespace(source_version=source.version, published_at=source.fields["publishedAt"].value)
        profile = b"synthetic canonical vector profile"
        payload = fixture_render()
        stored = {"visibility": "current", "descriptor": {"kind": "vector", "caption": "Vector", "stem": "cursor-" + "1" * 64},
                  "pngSha256": sha256(payload).hexdigest(), "png": payload, "profile": profile,
                  "profileSha256": sha256(profile).hexdigest()}
        with (
            patch("creator_portfolio_guest.read_legacy_public_regular_witness", return_value=witness) as read_witness,
            patch("creator_portfolio_guest.read_legacy_assets", return_value=stored) as read_assets,
        ):
            self.assertEqual(self.get(app, alias, suffix)[0], "200 OK")
            read_witness.assert_called_once_with(db, "fixture", ident)
            read_assets.assert_called_once_with(db, "fixture", witness)
            for field, wrong in (("source_version", CREATED), ("published_at", "2020-01-01T00:00:00Z")):
                original = getattr(witness, field)
                setattr(witness, field, wrong)
                read_assets.reset_mock()
                self.assertEqual(self.get(app, alias, suffix)[0], "404 Not Found")
                read_assets.assert_not_called()
                setattr(witness, field, original)
            for binding, row in ((("regularGalleryHeads", ident), head), (("regularGalleryStableSlots", stable), slot)):
                db.rows[binding] = row
                read_witness.reset_mock()
                with patch("creator_portfolio_guest.read_current_regular_catalog_assets", side_effect=Unavailable()) as native:
                    self.assertEqual(self.get(app, alias, suffix)[0], "404 Not Found")
                    native.assert_called_once()
                    read_witness.assert_not_called()
                del db.rows[binding]

    def test_regular_image_reads_only_exact_target_even_with_unrelated_expert_or_sibling_failure(self):
        db, alias, app = self.fixture()
        status, data = self.json(app, alias, "regular/latest")
        self.assertEqual(status, "200 OK")
        item, = data["items"]
        target = ("designs", UID + "_1")
        source = db.rows[target]
        # A second eligible row without assets and a broken unrelated Expert
        # query must still prevent a complete list, but not this exact image.
        db.rows[("designs", UID + "_2")] = Document(source.version, source.fields | {"slot": "2"})
        with (
            patch.object(db, "request", side_effect=AssertionError("unrelated Expert query")) as expert,
            patch("creator_portfolio_guest._read_creator_regular_assets", wraps=_read_creator_regular_assets) as assets,
        ):
            code, headers, raw = self.get(app, alias, "regular/" + item["id"] + ".png")
            self.assertEqual((code, headers["Content-Type"], raw), ("200 OK", "image/png", fixture_render()))
            self.assertEqual(sha256(raw).hexdigest(), item["imageSha256"])
            expert.assert_not_called()
            self.assertEqual(1, assets.call_count)
            self.assertEqual((UID + "_1", source.version, source.fields["publishedAt"].value), assets.call_args.args[2:])

    def test_regular_image_unknown_hidden_or_ambiguous_id_never_reads_assets(self):
        db, alias, app = self.fixture()
        _, data = self.json(app, alias, "regular/latest")
        item, = data["items"]
        target = ("designs", UID + "_1")
        original = db.rows[target]
        with patch("creator_portfolio_guest._read_creator_regular_assets") as assets:
            self.assertEqual(self.get(app, alias, "regular/" + "f" * 32 + ".png")[0], "404 Not Found")
            db.rows[target] = Document(original.version, original.fields | {"status": "hidden"})
            self.assertEqual(self.get(app, alias, "regular/" + item["id"] + ".png")[0], "404 Not Found")
            db.rows[target] = original
            with patch("creator_portfolio_guest._opaque", return_value=item["id"]):
                self.assertEqual(self.get(app, alias, "regular/" + item["id"] + ".png")[0], "404 Not Found")
            assets.assert_not_called()

    def test_regular_image_legacy_branch_requires_exact_witness_and_both_native_links_absent(self):
        db, alias, app = self.fixture()
        _, data = self.json(app, alias, "regular/latest")
        item, = data["items"]
        ident = UID + "_1"
        source = db.rows[("designs", ident)]
        stable = sha256(("pointify-regular-private-slot-v1\n" + ident).encode("ascii")).hexdigest()
        head_row = db.rows.pop(("regularGalleryHeads", ident))
        db.rows.pop(("regularGalleryStableSlots", stable))
        witness = SimpleNamespace(source_version=source.version, published_at=source.fields["publishedAt"].value)
        payload = fixture_render()
        stored = {"descriptor": {"kind": "vector", "caption": "Vector"}, "pngSha256": sha256(payload).hexdigest(),
                  "png": payload}
        suffix = "regular/" + item["id"] + ".png"
        with (
            patch("creator_portfolio_guest.read_legacy_public_regular_witness", return_value=witness) as read_witness,
            patch("creator_portfolio_guest.read_legacy_assets", return_value=stored) as read_assets,
        ):
            self.assertEqual(self.get(app, alias, suffix)[2], payload)
            read_witness.assert_called_once_with(db, "fixture", ident)
            read_assets.assert_called_once_with(db, "fixture", witness)
            read_assets.reset_mock()
            witness.source_version = CREATED
            self.assertEqual(self.get(app, alias, suffix)[0], "404 Not Found")
            read_assets.assert_not_called()
            db.rows[("regularGalleryHeads", ident)] = head_row  # partial native binding: no legacy fallback
            read_witness.reset_mock()
            self.assertNotEqual(self.get(app, alias, suffix)[0], "200 OK")
            read_witness.assert_not_called()

    def test_random_reincarnated_and_erasing_aliases_never_disclose_profile(self):
        db, alias, app = self.fixture()
        self.assertEqual(self.json(app, "f" * 32, "regular/latest")[0], "404 Not Found")
        self.assertEqual(self.get(app, alias, "regular/latest", query="owner=" + UID)[0], "404 Not Found")
        _, erase = native_erasure_operation_path(UID)
        fence = ("communityAccountErasureOwnerFences", erase.upper())
        db.rows[fence] = Document(AT, {})
        self.assertEqual(self.json(app, alias, "regular/latest"), ("404 Not Found", {"status": "not_found"}))
        del db.rows[fence]
        db.rows[("communityAccountErasureAccountGenerations", UID)] = Document(AT, {"createdAtMs": 1740000000001})
        self.assertEqual(self.json(app, alias, "expert/latest")[0], "404 Not Found")

    def test_hidden_deleted_and_sibling_assets_and_every_exact_page(self):
        db, alias, app = self.fixture()
        owner = sha256(UID.encode("ascii")).hexdigest()
        payload = fixture_render()
        for index in range(12):
            job = f'{index + 10:064x}'
            private_id = owner + "-" + job
            public_id = sha256(private_id.encode("ascii")).hexdigest()
            db.rows[("expertV2TrustedJobs", private_id)] = Document(AT, {
                "status": "published", "owner": owner, "publicationId": public_id,
            })
            db.rows[("expertV2PrivateReviews", private_id)] = Document(AT, {"ownerUid": UID})
            db.rows[("expertV2PublicMedia", public_id)] = Document(AT, {
                "ownerKey": owner, "status": "published", "publishedAt": Timestamp(AT),
                "payload": payload, "mime": "image/png", "sha256": sha256(payload).hexdigest(),
                "hotspotX": .5, "hotspotY": .5,
            })
        db.rows[("expertV2PublicMedia", "f" * 64)] = Document(AT, {"ownerKey": "f" * 64, "status": "published"})
        code, head = self.json(app, alias, "expert/latest")
        self.assertEqual(code, "200 OK")
        self.assertEqual(10, len(head["items"]))
        code, page = self.json(app, alias, "expert/" + head["next"])
        self.assertEqual(code, "200 OK")
        self.assertEqual(3, len(page["items"]))
        self.assertEqual(head["revision"], page["revision"])
        self.assertIsNone(page["next"])
        self.assertFalse({r["id"] for r in head["items"]} & {r["id"] for r in page["items"]})
        # Retire exactly one mapped row: old page token is invalid, other items survive.
        oid, row = next((key, row) for key, row in db.rows.items() if key[0] == "expertV2PublicMedia"
                        and row.fields.get("ownerKey") == owner)
        db.rows[oid] = Document(AT, row.fields | {"publicationVisibility": "hidden"})
        self.assertEqual(self.json(app, alias, "expert/" + head["next"])[0], "404 Not Found")
        db.rows[oid] = Document(AT, row.fields | {"status": "deleted"})
        _, reduced = self.json(app, alias, "expert/latest")
        _, rest = self.json(app, alias, "expert/" + reduced["next"])
        old_ids = {item["id"] for item in head["items"] + page["items"]}
        current_ids = {item["id"] for item in reduced["items"] + rest["items"]}
        (retired,) = old_ids - current_ids
        self.assertEqual(self.get(app, alias, "expert/" + retired + ".png")[0], "404 Not Found")
        self.assertEqual(self.json(app, alias, "regular/latest")[0], "200 OK")

    def test_unsupported_legacy_owner_proof_does_not_render_partial_profile(self):
        db, alias, app = self.fixture()
        owner = sha256(UID.encode("ascii")).hexdigest()
        ident, row = next((path, row) for path, row in db.rows.items() if path[0] == "expertV2PublicMedia"
                          and row.fields.get("ownerKey") == owner)
        job, = [path for path, value in db.rows.items() if path[0] == "expertV2TrustedJobs"
                and value.fields.get("publicationId") == ident[1]]
        del db.rows[job]
        self.assertEqual(self.json(app, alias, "regular/latest"), ("404 Not Found", {"status": "not_found"}))
        self.assertEqual(self.json(app, alias, "expert/latest"), ("404 Not Found", {"status": "not_found"}))

    def selected_fixture(self):
        from regular_firestore_contract import read_current_regular_catalog_assets
        db, alias, app = self.fixture()
        _, data = self.json(app, alias, "regular/latest")
        item, = data["items"]
        ident = UID + "_1"
        source = db.rows[("designs", ident)]
        asset = db.transact(lambda tx: (read_current_regular_catalog_assets(
            db, tx, ident, source_version=source.version, published_at=source.fields["publishedAt"].value,
        ), []), read_only=True)
        target = {"id": item["id"], "stem": asset["descriptor"]["stem"],
                  "pngSha256": asset["pngSha256"], "profileSha256": asset["profileSha256"]}
        return db, {"schema": 1, "creatorAlias": alias, "targets": [target]}, source, asset

    def test_selected_native_pair_is_exact_and_does_not_read_sibling_assets(self):
        from base64 import b64decode
        from regular_gallery_selected import read_selected_regular, _canonical
        from regular_firestore_contract import read_current_regular_catalog_assets
        db, request, source, asset = self.selected_fixture()
        db.rows[("designs", UID + "_2")] = Document(source.version, source.fields | {"slot": "2"})
        before = dict(db.rows)
        with (
            patch.object(db, "request", side_effect=AssertionError("unrelated Expert query")) as expert,
            patch("regular_gallery_selected.read_current_regular_catalog_assets",
                  wraps=read_current_regular_catalog_assets) as native,
        ):
            out = read_selected_regular(db, request)
            expert.assert_not_called()
            native.assert_called_once_with(db, "fixture", UID + "_1", source_version=source.version,
                                           published_at=source.fields["publishedAt"].value)
        row, = out["rows"]
        self.assertEqual(b64decode(row["pngBase64"]), fixture_render())
        self.assertEqual(b64decode(row["profileBase64"]), asset["profile"])
        meta = {key: value for key, value in row.items() if not key.endswith("Base64")}
        manifest = {"schema": 1, "kind": "selected-regular", "creatorAlias": request["creatorAlias"],
                    "rows": [meta]}
        self.assertEqual(out["revision"], sha256(_canonical(manifest)).hexdigest())
        self.assertEqual(meta["row"]["stem"], request["targets"][0]["stem"])
        self.assertNotIn(UID, json.dumps(out))
        self.assertNotIn("stableId", json.dumps(out))
        self.assertEqual(db.rows, before)

    def test_selected_native_denies_unknown_hidden_duplicate_stale_and_erasure(self):
        from regular_gallery_selected import read_selected_regular
        db, request, source, _ = self.selected_fixture()
        target, = request["targets"]
        for invalid in (
            request | {"targets": [target, target]},
            request | {"targets": [target | {"id": "f" * 32}]},
            request | {"creatorAlias": "f" * 32},
            request | {"targets": [target | {"stem": "cursor-" + "f" * 64}]},
            request | {"targets": [target | {"pngSha256": "f" * 64}]},
            request | {"targets": [target | {"profileSha256": "f" * 64}]},
        ):
            with self.subTest(invalid=invalid):
                with self.assertRaises(Exception):
                    read_selected_regular(db, invalid)
        db.rows[("designs", UID + "_1")] = Document(source.version, source.fields | {"status": "hidden"})
        with patch("regular_gallery_selected.read_current_regular_catalog_assets") as native:
            with self.assertRaises(Exception):
                read_selected_regular(db, request)
            native.assert_not_called()
        db.rows[("designs", UID + "_1")] = Document(CREATED, source.fields)
        with self.assertRaises(Exception):
            read_selected_regular(db, request)
        db.rows[("designs", UID + "_1")] = source
        with patch("regular_gallery_selected._opaque", return_value=target["id"]):
            with self.assertRaises(Exception):
                read_selected_regular(db, request)
        _, erase = native_erasure_operation_path(UID)
        db.rows[("communityAccountErasureOwnerFences", erase.upper())] = Document(AT, {})
        with self.assertRaises(Exception):
            read_selected_regular(db, request)

    def test_selected_wsgi_is_default_off_and_reuses_exact_owner_writer_claims(self):
        from io import BytesIO
        from regular_gallery_github_library import WRITER_AUDIENCE, WRITER_CLAIMS
        from regular_gallery_selected import ROUTE, _make_selected
        db, request, _, _ = self.selected_fixture()
        factory_calls = []

        def factory():
            factory_calls.append(True)
            return db

        def call(app):
            body = json.dumps(request).encode("ascii")
            statuses = []
            raw = b"".join(app({"PATH_INFO": ROUTE, "REQUEST_METHOD": "POST", "CONTENT_TYPE": "application/json",
                               "CONTENT_LENGTH": str(len(body)), "wsgi.input": BytesIO(body),
                               "HTTP_AUTHORIZATION": "synthetic"}, lambda status, _: statuses.append(status)))
            return statuses[0], json.loads(raw)

        self.assertEqual(call(_make_selected(factory, None)), ("404 Not Found", {"status": "not_found"}))
        with patch("regular_gallery_selected._verify", return_value=False) as verify:
            self.assertEqual(call(_make_selected(factory, None, enabled=True)),
                             ("403 Forbidden", {"status": "forbidden"}))
            verify.assert_called_once_with("synthetic", None, audience=WRITER_AUDIENCE,
                                           required=WRITER_CLAIMS, allow_github_x5t=True)
        self.assertFalse(factory_calls)
        with patch("regular_gallery_selected._verify", return_value=True):
            status, out = call(_make_selected(factory, None, enabled=True))
            self.assertEqual(status, "200 OK")
            self.assertEqual(out["kind"], "selected-regular")
        self.assertEqual(factory_calls, [True])

    def test_selected_runtime_requires_all_flags_and_exact_preview_service(self):
        from render_wsgi import _LIBRARY_RUNTIME, _LIBRARY_WRITER_RUNTIME, _SELECTED_LIBRARY_RUNTIME
        from regular_gallery_selected import ROUTE
        full = _PREVIEW_RENDER | {_LIBRARY_RUNTIME: "1", _LIBRARY_WRITER_RUNTIME: "1",
                                  _SELECTED_LIBRARY_RUNTIME: "1", _CREATOR_GUEST_RUNTIME: "1"}
        cases = [(True, full, True), (False, full, False)]
        for flag in (_LIBRARY_RUNTIME, _LIBRARY_WRITER_RUNTIME, _SELECTED_LIBRARY_RUNTIME, _CREATOR_GUEST_RUNTIME):
            cases += [(True, full | {flag: "01"}, False), (True, {k: v for k, v in full.items() if k != flag}, False)]
        cases += [(True, full | {key: "other"}, False) for key in _PREVIEW_RENDER]
        for preview, environment, expected in cases:
            with (
                self.subTest(preview=preview, environment=environment),
                patch.dict(os.environ, environment, clear=True),
                patch("render_wsgi.enabled", return_value=preview),
                patch("render_wsgi.staged_worker"),
                patch("regular_gallery_selected._verify", return_value=False) as verify,
                patch("firestore_server.Firestore") as transport,
            ):
                statuses = []
                app = create_app()
                body = b"".join(app({"PATH_INFO": ROUTE, "REQUEST_METHOD": "POST"},
                                    lambda status, _: statuses.append(status)))
                self.assertEqual(statuses, ["403 Forbidden" if expected else "404 Not Found"])
                self.assertEqual(json.loads(body), {"status": "forbidden" if expected else "not_found"})
                self.assertEqual(verify.called, expected)
                transport.assert_not_called()  # No credentials or database before authentication.

    def test_selected_mounted_route_uses_exact_preview_read_deadline_and_original_pair(self):
        from io import BytesIO
        from time import monotonic
        from render_wsgi import _LIBRARY_RUNTIME, _LIBRARY_WRITER_RUNTIME, _SELECTED_LIBRARY_RUNTIME
        from regular_gallery_selected import ROUTE, _READ_SECONDS
        db, request, _, asset = self.selected_fixture()
        env = _PREVIEW_RENDER | {_LIBRARY_RUNTIME: "1", _LIBRARY_WRITER_RUNTIME: "1",
                                 _SELECTED_LIBRARY_RUNTIME: "1", _CREATOR_GUEST_RUNTIME: "1"}
        body = json.dumps(request).encode("ascii")
        before = monotonic()
        with (
            patch.dict(os.environ, env, clear=True),
            patch("render_wsgi.enabled", return_value=True),
            patch("render_wsgi.staged_worker"),
            patch("regular_gallery_selected._verify", return_value=True),
            patch("firestore_server.Firestore", return_value=db) as transport,
        ):
            app = create_app()
            statuses = []
            raw = b"".join(app({"PATH_INFO": ROUTE, "REQUEST_METHOD": "POST", "CONTENT_TYPE": "application/json",
                               "CONTENT_LENGTH": str(len(body)), "wsgi.input": BytesIO(body)},
                               lambda status, _: statuses.append(status)))
            after = monotonic()
        self.assertEqual(statuses, ["200 OK"])
        row, = json.loads(raw)["rows"]
        self.assertEqual((row["pngSha256"], row["profileSha256"]), (asset["pngSha256"], asset["profileSha256"]))
        transport.assert_called_once()
        self.assertEqual(transport.call_args.args, ("pointify-community-preview",))
        kwargs = transport.call_args.kwargs
        self.assertEqual(set(kwargs), {"oauth_token", "read_deadline"})
        self.assertTrue(callable(kwargs["oauth_token"]))
        self.assertLessEqual(before + _READ_SECONDS, kwargs["read_deadline"])
        self.assertLessEqual(kwargs["read_deadline"], after + _READ_SECONDS)

    def test_selected_route_cannot_fall_through_to_public_gallery_or_full_library(self):
        from regular_gallery_selected import ROUTE
        from unittest.mock import Mock
        generic, full = Mock(), Mock()
        app = create_render_wsgi(lambda *_: [], gallery=generic, library_snapshot=full)
        statuses = []
        body = b"".join(app({"PATH_INFO": ROUTE, "REQUEST_METHOD": "GET"}, lambda status, _: statuses.append(status)))
        self.assertEqual(statuses, ["404 Not Found"])
        self.assertEqual(json.loads(body), {"status": "not_found"})
        generic.assert_not_called()
        full.assert_not_called()


    def test_selected_rejects_bad_http_frames_before_database_access(self):
        from io import BytesIO
        from unittest.mock import Mock
        from regular_gallery_selected import ROUTE, _make_selected, _MAX_REQUEST
        _, request, _, _ = self.selected_fixture()
        valid = json.dumps(request, separators=(",", ":")).encode("ascii")
        target, = request["targets"]
        cases = (
            (valid, {"REQUEST_METHOD": "GET"}),
            (valid, {"QUERY_STRING": "unexpected=1"}),
            (valid, {"CONTENT_TYPE": "text/plain"}),
            (valid, {"HTTP_TRANSFER_ENCODING": "chunked"}),
            (valid, {"HTTP_CONTENT_ENCODING": "gzip"}),
            (valid, {"CONTENT_LENGTH": str(len(valid) + 1)}),
            (b"x" * (_MAX_REQUEST + 1), {}),
            (b'{"schema":1,' + valid[1:], {}),
            (valid.replace(b'"id":', b'"id":"' + b'a' * 32 + b'","id":', 1), {}),
            (json.dumps(request | {"schema": True}).encode("ascii"), {}),
            (json.dumps(request | {"targets": []}).encode("ascii"), {}),
            (json.dumps(request | {"targets": [target] * 5}).encode("ascii"), {}),
            (json.dumps(request | {"extra": "unsupported"}).encode("ascii"), {}),
        )
        factory = Mock(side_effect=AssertionError("invalid frame must not access database"))
        app = _make_selected(factory, None, enabled=True)
        with patch("regular_gallery_selected._verify", return_value=True):
            for raw, overrides in cases:
                with self.subTest(overrides=overrides, bytes=len(raw)):
                    env = {"PATH_INFO": ROUTE, "REQUEST_METHOD": "POST", "CONTENT_TYPE": "application/json",
                           "CONTENT_LENGTH": str(len(raw)), "wsgi.input": BytesIO(raw)} | overrides
                    statuses = []
                    result = b"".join(app(env, lambda status, _: statuses.append(status)))
                    self.assertEqual(statuses, ["400 Bad Request"])
                    self.assertEqual(json.loads(result), {"status": "invalid_request"})
        factory.assert_not_called()
