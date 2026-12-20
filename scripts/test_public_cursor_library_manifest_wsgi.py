"""Synthetic unmounted manifest WSGI tests; never call a live service."""
from dataclasses import replace
import json
import unittest

from firebase_gallery_catalog import Unavailable
from firebase_library_exact_top import LibraryCoverageUnavailable
from public_cursor_library_manifest_wsgi import make_library_manifest_wsgi
from test_firebase_library_exact_top import UID, populated
from test_stage_public_cursor_library import stage

PATH = "/_fixture/library-manifest"


def invoke(app, **changes):
    observed = []
    response = b"".join(app({"PATH_INFO": PATH, "REQUEST_METHOD": "GET"} | changes,
                            lambda status, headers: observed.append((status, dict(headers)))))
    return *observed[0], response


class ManifestTransportTests(unittest.TestCase):
    def test_only_authorized_fixed_request_runs_one_complete_stage(self):
        db, _, _, _ = populated()
        app = make_library_manifest_wsgi(path=PATH, authorize=lambda request: request.get("fixture") is True,
                                         read_complete_stage=lambda: stage(db))
        for request, expected in (({}, "403"), ({"QUERY_STRING": "filter=regular"}, "400"),
                                  ({"CONTENT_LENGTH": "1"}, "400"), ({"REQUEST_METHOD": "POST"}, "400"),
                                  ({"HTTP_TRANSFER_ENCODING": "chunked"}, "400"), ({"PATH_INFO": PATH + "/asset"}, "404")):
            result, _, _ = invoke(app, **request)
            self.assertTrue(result.startswith(expected))
        self.assertEqual(0, db.read_transactions)
        status, headers, body = invoke(app, fixture=True)
        self.assertEqual("200 OK", status)
        self.assertEqual("no-store", headers["Cache-Control"])
        self.assertEqual(1, db.read_transactions)
        self.assertEqual(8, len(json.loads(body)["assets"]))
        self.assertNotIn(UID.encode(), body)

    def test_proven_original_unavailable_is_distinct_from_other_catalog_failures(self):
        for error, expected in (
            (LibraryCoverageUnavailable("regular-canonical-proof-unavailable"), "original-unavailable"),
            (LibraryCoverageUnavailable("vector-missing-published-at"), "catalog-unavailable"),
            (Unavailable(UID), "catalog-unavailable"),
        ):
            def fail():
                raise error
            app = make_library_manifest_wsgi(path=PATH, authorize=lambda _: True, read_complete_stage=fail)
            status, _, body = invoke(app)
            self.assertEqual("503 Service Unavailable", status)
            self.assertEqual({"error": expected}, json.loads(body))

    def test_corrupt_metadata_or_incomplete_pair_never_leaves_boundary(self):
        db, _, _, _ = populated()
        genuine = stage(db)
        for edit in (lambda manifest: manifest.update(privateOwner=UID),
                     lambda manifest: manifest["assets"].pop(),
                     lambda manifest: manifest["assets"][0].update(profileBytes=UID)):
            data = json.loads(genuine.manifest)
            edit(data)
            changed = replace(genuine, manifest=json.dumps(
                data, separators=(",", ":"), sort_keys=True,
            ).encode("ascii"))
            app = make_library_manifest_wsgi(path=PATH, authorize=lambda _: True, read_complete_stage=lambda: changed)
            status, _, body = invoke(app)
            self.assertEqual("503 Service Unavailable", status)
            self.assertEqual(b'{"error":"catalog-unavailable"}', body)
