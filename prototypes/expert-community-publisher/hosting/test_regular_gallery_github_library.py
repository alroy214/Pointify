"""Offline signed-job, staged manifest, and single-file mount regression."""
from hashlib import sha256
from io import BytesIO
import json
from time import time
from types import MappingProxyType, SimpleNamespace
import unittest
from unittest.mock import Mock, patch

import jwt
from cryptography.hazmat.primitives.asymmetric import rsa

import regular_gallery_github_library as library
from regular_gallery_github_read import ISSUER
from render_wsgi import (CATALOG_TOP_THREE, REGULAR_ASSETS, _catalog_log_last, _library_backend_denial,
                         create_render_wsgi, _read_installed_guest_expert)
from firebase_library_exact_top import LibraryCoverageUnavailable
from firebase_gallery_catalog import Unavailable
from stage_public_cursor_library import StagedCursorLibrary


class LibraryRoutesTest(unittest.TestCase):
    def test_installed_guest_uses_exact_same_public_client_and_fails_closed(self):
        ident = "a" * 64
        responses = []
        seen = []
        png = b"synthetic exact witness bytes"
        def guest(env, start):
            seen.append((env["REQUEST_METHOD"], env["PATH_INFO"], env["HTTP_AUTHORIZATION"],
                         env.get("QUERY_STRING", ""), env["CONTENT_LENGTH"]))
            start("200 OK", [("Content-Type", "image/png"), ("Content-Length", str(len(png)))])
            return [png]
        mount = create_render_wsgi(lambda *_: [], client=guest)
        self.assertEqual([png], mount({"PATH_INFO": "/api/expert/v2/public/" + ident,
                                       "REQUEST_METHOD": "GET"},
                                      lambda code, headers: responses.append((code, headers))))
        self.assertEqual(png, _read_installed_guest_expert(guest, ident))
        self.assertEqual(seen[0], seen[1])
        self.assertEqual(("GET", "/v2/community/expert/public/" + ident, "", "", "0"), seen[1])
        for code, mime, size in (("404 Not Found", "image/png", len(png)),
                                 ("503 Service Unavailable", "image/png", len(png)),
                                 ("200 OK", "application/json", len(png)),
                                 ("200 OK", "image/png", len(png) + 1)):
            def rejected(env, start):
                start(code, [("Content-Type", mime), ("Content-Length", str(size))])
                return [png]
            with self.assertRaises(Unavailable):
                _read_installed_guest_expert(rejected, ident)
        with self.assertRaises(Unavailable):
            _read_installed_guest_expert(guest, "../bad")
        self.assertEqual(2, len(seen))

    @classmethod
    def setUpClass(cls):
        cls.key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        cls.second = rsa.generate_private_key(public_exponent=65537, key_size=2048)

    def setUp(self):
        stem = "cursor-" + "b" * 64
        self.name = stem + ".png"
        self.files = {self.name: b"synthetic PNG", stem + ".pointify": b"synthetic profile"}
        row = {"row": {"kind": "vector", "stem": stem, "caption": "Vector",
                       "publishedAt": "2026-01-01T00:00:00.000000000Z"},
               "pngDigest": sha256(self.files[self.name]).hexdigest(),
               "profileDigest": sha256(self.files[stem + ".pointify"]).hexdigest()}
        projection = {"vector": [row], "expert": []}
        self.revision = sha256(json.dumps(projection, sort_keys=True, separators=(",", ":")).encode("ascii")).hexdigest()
        sources = tuple({"revision": self.revision, "complete": True, "rows": projection[k]}
                        for k in ("vector", "expert"))
        manifest = json.dumps({"schema": 1, "revision": self.revision, "assets": [
            {"file": name, "bytes": len(blob), "sha256": sha256(blob).hexdigest()}
            for name, blob in sorted(self.files.items())
        ]}, sort_keys=True, separators=(",", ":")).encode("ascii")
        self.stage = Mock(return_value=StagedCursorLibrary(manifest, sources, MappingProxyType(self.files)))
        self.jwks = Mock(get_signing_key=Mock(return_value=SimpleNamespace(key=self.key.public_key())))
        self.catalog = Mock(return_value=[b"catalog"])
        self.regular = Mock(return_value=[b"regular"])
        self.mount = create_render_wsgi(lambda *_: [b"health"], catalog_snapshot=self.catalog,
                                        regular_proof=self.regular,
                                        library_snapshot=library._make_library(self.stage, self.jwks, enabled=True))
        self.selector = {"revision": self.revision, "file": self.name,
                         "sha256": sha256(self.files[self.name]).hexdigest()}

    def request(self, path, data=None, *, override=None, key=None, mount=None, raw=None, envelope=None):
        now = int(time())
        claims = library.CLAIMS | {"iss": ISSUER, "aud": library.AUDIENCE, "iat": now,
                                   "nbf": now - 1, "exp": now + 300} | (override or {})
        token = jwt.encode(claims, key or self.key, algorithm="RS256",
                           headers={"kid": "synthetic", "x5t": "A" * 27})
        response = []
        body = raw if raw is not None else (b"" if data is None else json.dumps(data).encode("ascii"))
        result = b"".join((mount or self.mount)({
            "PATH_INFO": path, "REQUEST_METHOD": "POST" if body else "GET",
            "CONTENT_LENGTH": str(len(body)), "CONTENT_TYPE": "application/json" if body else "",
            "wsgi.input": BytesIO(body), "HTTP_AUTHORIZATION": "Bearer " + token,
        } | (envelope or {}), lambda status, headers: response.append((status, dict(headers)))))
        return response[0] + (result,)

    def test_gallery_app_may_read_only_the_manifest_and_bundle(self):
        actor = "371642217"
        reader = library._make_library(self.stage, self.jwks, enabled=True,
                                       event_writer_actor_id=actor)
        claims = {
            "aud": library.EVENT_WRITER_AUDIENCE,
            "workflow_ref": library.EVENT_WRITER_WORKFLOW,
            "job_workflow_ref": library.EVENT_WRITER_WORKFLOW,
            "environment": library.EVENT_WRITER_ENVIRONMENT,
            "actor_id": actor,
            "sub": library.CLAIMS["sub"].replace(library.ENVIRONMENT, library.EVENT_WRITER_ENVIRONMENT),
        }
        self.assertEqual("200 OK", self.request(library.MANIFEST_ROUTE, override=claims, mount=reader)[0])
        self.assertEqual("200 OK", self.request(library.BUNDLE_ROUTE, override=claims, mount=reader)[0])
        for route, content in ((library.ASSET_ROUTE, self.selector), (library.CATALOG_ROUTE, None),
                               (library.BUNDLE_ROUTE, self.selector)):
            with self.subTest(route=route, content=content is not None):
                self.assertEqual("403 Forbidden", self.request(route, content, override=claims, mount=reader)[0])
        self.assertEqual("403 Forbidden", self.request(library.MANIFEST_ROUTE, override=claims)[0])
        for field, forged in (("actor_id", library.OWNER_ID), ("aud", library.WRITER_AUDIENCE),
                              ("job_workflow_ref", library.WRITER_WORKFLOW), ("ref", "refs/heads/review"),
                              ("repository_id", "999"), ("event_name", "pull_request")):
            with self.subTest(field=field):
                code, _, _ = self.request(library.MANIFEST_ROUTE, override=claims | {field: forged}, mount=reader)
                self.assertEqual("403 Forbidden", code)
        self.assertEqual(2, self.stage.call_count)

    def test_receives_manifest_and_current_exact_file_with_independent_fresh_stage(self):
        state, headers, body = self.request(library.MANIFEST_ROUTE)
        self.assertEqual(("200 OK", "application/json"), (state, headers["Content-Type"]))
        self.assertEqual(self.revision, json.loads(body)["revision"])
        state, headers, body = self.request(library.ASSET_ROUTE, self.selector)
        self.assertEqual(("200 OK", "application/octet-stream", "no-store"),
                         (state, headers["Content-Type"], headers["Cache-Control"]))
        self.assertEqual(self.files[self.name], body)
        self.assertEqual(self.stage.call_count, 2)

    def test_writer_can_read_only_exact_bundle_and_fresh_manifest_with_own_flag(self):
        claims = library.WRITER_CLAIMS | {"aud": library.WRITER_AUDIENCE}
        self.assertEqual("403 Forbidden", self.request(library.BUNDLE_ROUTE, override=claims)[0])
        self.stage.assert_not_called()
        mount = create_render_wsgi(lambda *_: [], library_snapshot=library._make_library(
            self.stage, self.jwks, enabled=True, writer_enabled=True,
        ))
        for path, data in ((library.ASSET_ROUTE, self.selector),
                           (library.CATALOG_ROUTE, {"revision": self.revision})):
            self.assertEqual("403 Forbidden", self.request(path, data, mount=mount, override=claims)[0])
        for changed in ({"actor_id": "1"}, {"workflow_ref": library.WORKFLOW}, {"environment": library.ENVIRONMENT},
                        {"aud": library.AUDIENCE}, {"sub": library.CLAIMS["sub"]}, {"ref": "refs/heads/other"}):
            self.assertEqual("403 Forbidden", self.request(library.BUNDLE_ROUTE, mount=mount,
                                                            override=claims | changed)[0])
        self.stage.assert_not_called()
        self.assertEqual("200 OK", self.request(library.BUNDLE_ROUTE, mount=mount, override=claims)[0])
        self.assertEqual("200 OK", self.request(library.MANIFEST_ROUTE, mount=mount, override=claims)[0])
        self.assertEqual("200 OK", self.request(library.ASSET_ROUTE, self.selector, mount=mount)[0])
        self.assertEqual(3, self.stage.call_count)

    def test_bundle_fetches_one_stage_and_preserves_wire_order_and_current_bytes(self):
        status, headers, body = self.request(library.BUNDLE_ROUTE)
        self.assertEqual("200 OK", status)
        self.assertEqual("application/octet-stream", headers["Content-Type"])
        self.assertEqual(str(len(body)), headers["Content-Length"])
        self.assertEqual("no-store", headers["Cache-Control"])
        self.assertTrue(body.startswith(b"POINTIFY-LIBRARY/1\n"))
        offset = len(library.BUNDLE_MAGIC)
        sections = []
        for _ in range(2):
            length = int.from_bytes(body[offset:offset + 4], "big")
            offset += 4
            sections.append(body[offset:offset + length])
            offset += length
        manifest, catalog = sections
        self.assertEqual(self.stage.return_value.manifest, manifest)
        self.assertEqual(self.revision, json.loads(catalog)["revision"])
        for row in json.loads(manifest)["assets"]:
            self.assertEqual(self.files[row["file"]], body[offset:offset + row["bytes"]])
            offset += row["bytes"]
        self.assertEqual(offset, len(body))
        self.stage.assert_called_once_with()

    def test_bundle_materialized_after_old_deadline_stays_within_new_bound(self):
        from firestore_server import gallery_read_deadline
        with patch.object(library, "monotonic", side_effect=[100, 146]):
            status, headers, body = self.request(library.BUNDLE_ROUTE)
        self.assertEqual("200 OK", status)
        self.assertEqual("application/octet-stream", headers["Content-Type"])
        self.assertTrue(body.startswith(library.BUNDLE_MAGIC))
        self.assertIsNone(gallery_read_deadline())

    def test_bundle_fails_closed_if_complete_bytes_arrive_after_shared_deadline(self):
        from firestore_server import gallery_read_deadline
        with patch.object(library, "monotonic", side_effect=[100, 150]):
            status, headers, body = self.request(library.BUNDLE_ROUTE)
        self.assertEqual("503 Service Unavailable", status)
        self.assertEqual("application/json", headers["Content-Type"])
        self.assertNotIn(library.BUNDLE_MAGIC, body)
        self.assertIsNone(gallery_read_deadline())

    def test_render_discovery_and_fresh_transport_share_one_privileged_cutoff(self):
        import os
        import render_wsgi as runtime
        from firestore_server import gallery_read_deadline
        config = runtime._PREVIEW_RENDER | {"POINTIFY_V2_PUBLICATION_API": "1",
                                           "GOOGLE_CLOUD_PROJECT": "pointify-community-preview",
                                           runtime._LIBRARY_RUNTIME: "1"}

        def worker(_, start):
            start("200 OK", [])
            return [b"ok"]

        def staged(db, *, discovery_factory, **_kwargs):
            self.assertEqual(150, gallery_read_deadline())
            self.assertEqual(140, db.read_deadline)
            fresh = discovery_factory()
            self.assertIsNot(db, fresh)
            self.assertEqual(db.read_deadline, fresh.read_deadline)
            self.assertTrue(db.catalog_snapshot and fresh.catalog_snapshot)
            return self.stage.return_value

        with patch.dict(os.environ, config, clear=True), \
                patch("render_wsgi.staged_worker", return_value=worker), \
                patch("preview_mount.adc_supplier") as adc, \
                patch.object(library, "_FixedGithubKeys", return_value=self.jwks), \
                patch.object(library, "monotonic", side_effect=[100, 101]), \
                patch("stage_public_cursor_library.stage_cursor_library", side_effect=staged) as stage:
            mount = runtime.create_app()
            status, _, body = self.request(library.BUNDLE_ROUTE, mount=mount)
        self.assertEqual("200 OK", status)
        self.assertTrue(body.startswith(library.BUNDLE_MAGIC))
        stage.assert_called_once()
        adc.assert_not_called()
        self.assertIsNone(gallery_read_deadline())

    def test_bundle_rejects_non_bodyless_and_wrong_identity_before_any_stage(self):
        for envelope in ({"QUERY_STRING": "x=1"}, {"HTTP_TRANSFER_ENCODING": "chunked"},
                         {"HTTP_CONTENT_ENCODING": "gzip"}, {"CONTENT_LENGTH": "1"}):
            self.assertEqual("400 Bad Request", self.request(library.BUNDLE_ROUTE, envelope=envelope)[0])
        self.assertEqual("400 Bad Request", self.request(library.BUNDLE_ROUTE, {})[0])
        self.assertEqual("403 Forbidden", self.request(
            library.BUNDLE_ROUTE, override={"environment": "unrelated"},
        )[0])
        self.stage.assert_not_called()

    def test_bundle_oversize_or_bad_last_file_does_not_emit_a_partial_body(self):
        with patch.object(library, "MAX_LIBRARY_BYTES", sum(map(len, self.files.values())) - 1):
            status, headers, body = self.request(library.BUNDLE_ROUTE)
        self.assertEqual("503 Service Unavailable", status)
        self.assertEqual("application/json", headers["Content-Type"])
        self.assertNotIn(library.BUNDLE_MAGIC, body)
        self.files[sorted(self.files)[-1]] = b"bad last file"
        status, _, body = self.request(library.BUNDLE_ROUTE)
        self.assertEqual("503 Service Unavailable", status)
        self.assertNotIn(library.BUNDLE_MAGIC, body)

    def test_all_full_routes_use_fixed_failure_logger_without_reading_for_denied_jobs(self):
        def fail(*, note):
            note("regular-exact-asset", "original-unavailable")
            raise LibraryCoverageUnavailable("regular-canonical-proof-unavailable")

        backend = Mock()
        staged = Mock(side_effect=fail)
        mount = create_render_wsgi(lambda *_: [], library_snapshot=library._make_library(
            staged, self.jwks, enabled=True, backend_diagnostic=backend,
        ))
        for route, data in ((library.MANIFEST_ROUTE, None), (library.BUNDLE_ROUTE, None),
                            (library.CATALOG_ROUTE, {"revision": self.revision}),
                            (library.ASSET_ROUTE, self.selector)):
            forbidden = self.request(route, data, mount=mount, override={"environment": "wrong"})
            self.assertEqual("403 Forbidden", forbidden[0])
            self.assertEqual(0, staged.call_count - backend.call_count)
            response = self.request(route, data, mount=mount)
            self.assertEqual("503 Service Unavailable", response[0])
            if route in (library.MANIFEST_ROUTE, library.BUNDLE_ROUTE):
                self.assertEqual(b'{"error":"original-unavailable"}', response[2])
            else:
                self.assertEqual(b'{"status":"unavailable"}', response[2])
        self.assertEqual(4, staged.call_count)
        self.assertEqual(4, backend.call_count)
        for call in backend.call_args_list:
            self.assertEqual(("regular-exact-asset", "original-unavailable"), call.args)

    def test_catalog_unavailable_and_library_administration_logging_are_coarse(self):
        def broken(*, note):
            note("configuration", "backend-access")
            raise RuntimeError("PRIVATE_RAW_EXCEPTION")

        mount = create_render_wsgi(lambda *_: [], library_snapshot=library._make_library(
            broken, self.jwks, enabled=True, backend_diagnostic=_library_backend_denial,
        ))
        with patch.dict(_catalog_log_last, clear=True), self.assertLogs("gunicorn.error") as log:
            for route in (library.MANIFEST_ROUTE, library.BUNDLE_ROUTE):
                self.assertEqual(b'{"error":"catalog-unavailable"}', self.request(route, mount=mount)[2])
            _library_backend_denial("PRIVATE_RAW_EXCEPTION", "backend-access")
        self.assertEqual(1, len(log.output))
        self.assertTrue(log.output[0].endswith("library-read-unavailable phase=configuration reason=backend-access"))

    def test_catalog_same_revision_rows_only_and_rejects_private_extra_or_stale(self):
        status, headers, body = self.request(library.CATALOG_ROUTE, {"revision": self.revision})
        self.assertEqual(("200 OK", "application/json"), (status, headers["Content-Type"]))
        catalog = json.loads(body)
        self.assertEqual({"schema", "revision", "regular", "expert"}, catalog.keys())
        self.assertEqual(self.revision, catalog["regular"]["revision"])
        self.assertEqual([], catalog["expert"]["rows"])
        self.assertNotIn(b"synthetic PNG", body)
        self.assertEqual("503 Service Unavailable",
                         self.request(library.CATALOG_ROUTE, {"revision": "e" * 64})[0])
        self.assertEqual("403 Forbidden", self.request(library.CATALOG_ROUTE, {"revision": self.revision},
                                                       override={"environment": "wrong"})[0])
        self.stage.return_value._sources[0]["rows"][0]["row"]["uid"] = "not public"
        self.assertEqual("503 Service Unavailable",
                         self.request(library.CATALOG_ROUTE, {"revision": self.revision})[0])

    def test_wrong_identity_never_reads_manifest_or_bytes(self):
        for override in ({"workflow_ref": library.WORKFLOW.replace("community-cursor-library", "community-gallery-hourly")},
                         {"environment": "pointify-preview-gallery-top-three-readonly"},
                         {"aud": "urn:pointify:render:preview:regular-gallery-read:v1"},
                         {"sub": "repo:alroy214/Pointify:environment:" + library.ENVIRONMENT},
                         {"ref": "refs/heads/untrusted"}):
            self.assertEqual("403 Forbidden", self.request(library.MANIFEST_ROUTE, override=override)[0])
            self.assertEqual("403 Forbidden", self.request(library.ASSET_ROUTE, self.selector, override=override)[0])
        self.assertEqual("403 Forbidden", self.request(library.ASSET_ROUTE, self.selector, key=self.second)[0])
        self.stage.assert_not_called()

    def test_wrong_revision_digest_and_duplicate_keys_cannot_emit_bytes(self):
        for delta in ({"revision": "d" * 64}, {"sha256": "e" * 64}, {"file": "cursor-" + "f" * 64 + ".png"}):
            status, _, body = self.request(library.ASSET_ROUTE, self.selector | delta)
            self.assertEqual("503 Service Unavailable", status)
            self.assertNotIn(self.files[self.name], body)
        raw = json.dumps(self.selector).replace('"revision":', '"revision": "ignored", "revision":').encode()
        self.assertEqual("400 Bad Request", self.request(library.ASSET_ROUTE, raw=raw)[0])
        self.assertEqual(self.stage.call_count, 3)

    def test_disabled_does_not_fall_through_and_old_paths_unchanged(self):
        disabled = create_render_wsgi(lambda *_: [b"health"], gallery=Mock(return_value=[b"legacy"]))
        self.assertEqual("404 Not Found", self.request(library.MANIFEST_ROUTE, mount=disabled)[0])
        self.assertEqual("404 Not Found", self.request(library.ASSET_ROUTE, self.selector, mount=disabled)[0])
        self.assertEqual(b"catalog", b"".join(self.mount({"PATH_INFO": CATALOG_TOP_THREE}, None)))
        self.assertEqual(b"regular", b"".join(self.mount({"PATH_INFO": REGULAR_ASSETS}, None)))
        self.stage.assert_not_called()

    def test_owner_attribution_exact_run_only_and_actual_atomic_bundle(self):
        from test_stage_expert_attribution_v2 import fixture, RawFixture, UID
        from firestore_server import gallery_read_deadline
        source, _, _ = fixture()
        source_pin, run_pin = "a" * 40, "123456789"
        ordinary, authorized = [], []
        def normal():
            raw = RawFixture(source, enabled=False)
            ordinary.append(raw)
            return raw
        def owner():
            raw = RawFixture(source, enabled=True)
            authorized.append(raw)
            return raw
        with patch.object(library, "_FixedGithubKeys", return_value=self.jwks):
            mounted = library.make_github_gallery_library(
                normal, enabled=True, writer_enabled=True, discovery_factory=normal,
                owner_attribution_source=source_pin, owner_attribution_run=run_pin,
                owner_attribution_factory=owner, event_writer_actor_id="371642217")
        mount = create_render_wsgi(lambda *_: [], library_snapshot=mounted)
        claims = library._owner_attribution_claims(source_pin, run_pin) | {"aud": library.WRITER_AUDIENCE}
        for route, data in ((library.ASSET_ROUTE,self.selector),(library.CATALOG_ROUTE,{"revision":self.revision})):
            self.assertEqual("403 Forbidden",self.request(route,data,mount=mount,override=claims)[0])
        for frame in ({"QUERY_STRING":"schema=2"},{"CONTENT_LENGTH":"1"},{"HTTP_TRANSFER_ENCODING":"chunked"}):
            self.assertEqual("400 Bad Request",self.request(library.BUNDLE_ROUTE,mount=mount,override=claims,envelope=frame)[0])
        self.assertEqual([],authorized)
        code, _, bundle = self.request(library.BUNDLE_ROUTE,mount=mount,override=claims)
        self.assertEqual("200 OK",code)
        pos=len(library.BUNDLE_MAGIC)
        mlen=int.from_bytes(bundle[pos:pos+4],"big")
        manifest=bundle[pos+4:pos+4+mlen]
        pos+=4+mlen
        clen=int.from_bytes(bundle[pos:pos+4],"big")
        catalog=json.loads(bundle[pos+4:pos+4+clen])
        self.assertEqual(2,json.loads(manifest)["schema"])
        self.assertEqual(2,catalog["schema"])
        self.assertEqual(2,len(catalog["expertProof"]))
        self.assertEqual("200 OK",self.request(library.MANIFEST_ROUTE,mount=mount,override=claims)[0])
        self.assertEqual(2,len(authorized))
        for db in authorized:
            self.assertTrue(db.extra)
            self.assertEqual(1,db.read_transactions)
            self.assertEqual(source.rows,db.rows)
            self.assertIsNone(db._catalog_creator_transaction)
            self.assertIsNone(db._catalog_creator_read)
        for db in ordinary:
            self.assertEqual([],db.extra)
        self.assertNotIn(UID.encode(),manifest)
        self.assertIsNone(gallery_read_deadline())
        # A genuine proof failure in the admitted authoritative transaction
        # must not fall back to v1 or emit any partial bundle.
        def failed_owner():
            raw=RawFixture(source,enabled=True,foreign=True)
            authorized.append(raw)
            return raw
        with patch.object(library,"_FixedGithubKeys",return_value=self.jwks):
            failure=library.make_github_gallery_library(normal,enabled=True,writer_enabled=True,discovery_factory=normal,
                owner_attribution_source=source_pin,owner_attribution_run=run_pin,owner_attribution_factory=failed_owner)
        code, _, body=self.request(library.BUNDLE_ROUTE,mount=create_render_wsgi(lambda *_:[],library_snapshot=failure),override=claims)
        self.assertEqual("503 Service Unavailable",code)
        self.assertNotIn(library.BUNDLE_MAGIC,body)
        self.assertIsNone(authorized[-1]._catalog_creator_transaction)
        self.assertIsNone(authorized[-1]._catalog_creator_read)

    def test_v2_gate_default_off_and_ordinary_event_v1_compatibility(self):
        v2 = Mock(side_effect=AssertionError("unexpected private stage"))
        source, run = "a"*40, "123456789"
        owner = library._owner_attribution_claims(source,run) | {"aud":library.WRITER_AUDIENCE}
        def mounted(**kwargs):
            return create_render_wsgi(lambda *_:[],library_snapshot=library._make_library(self.stage,self.jwks,
                enabled=True,writer_enabled=True,event_writer_actor_id="371642217",read_attribution_stage=v2,**kwargs))
        off=mounted()
        self.assertEqual(1,json.loads(self.request(library.MANIFEST_ROUTE,mount=off,override=owner)[2])["schema"])
        on=mounted(owner_attribution_source=source,owner_attribution_run=run)
        self.assertEqual(1,json.loads(self.request(library.MANIFEST_ROUTE,mount=on)[2])["schema"])
        event={"aud":library.EVENT_WRITER_AUDIENCE,"workflow_ref":library.EVENT_WRITER_WORKFLOW,
               "job_workflow_ref":library.EVENT_WRITER_WORKFLOW,"environment":library.EVENT_WRITER_ENVIRONMENT,
               "actor_id":"371642217","sub":library.CLAIMS["sub"].replace(library.ENVIRONMENT,library.EVENT_WRITER_ENVIRONMENT)}
        self.assertEqual(1,json.loads(self.request(library.MANIFEST_ROUTE,mount=on,override=event)[2])["schema"])
        for change in ({"sha":"b"*40},{"job_workflow_sha":"b"*40},{"run_attempt":"2"},
                       {"run_id":"123456780"},{"job_workflow_ref":library.WORKFLOW},{"actor":"not-owner"}):
            code,_,body=self.request(library.MANIFEST_ROUTE,mount=on,override=owner|change)
            self.assertEqual("200 OK",code)
            self.assertEqual(1,json.loads(body)["schema"])
        self.assertEqual("403 Forbidden",self.request(library.MANIFEST_ROUTE,mount=on,override=owner,key=self.second)[0])
        v2.assert_not_called()
