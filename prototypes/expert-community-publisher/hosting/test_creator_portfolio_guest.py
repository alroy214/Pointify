"""Existing verified publishers and mounted creator reader, with synthetic Firestore."""
from hashlib import sha256
import json
import os
from unittest.mock import patch
import unittest

from creator_portfolio_guest import ROUTE_PREFIX, make_creator_guest_wsgi, read_creator_page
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

    def fixture(self):
        synthetic = SharedCreatorPublicationTest()
        db = synthetic.new_fixture()
        self.assertEqual("200 OK", invoke(db, None, "finalize", creator_enrollment=True)[0])
        synthetic.run_expert(db)
        alias, = [key for name, key in db.rows if name == "creatorPortfolioAliasEnrollments"]

        def request(method, endpoint, content):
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
