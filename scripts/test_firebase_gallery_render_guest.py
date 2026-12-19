import json
import unittest
from types import SimpleNamespace
from unittest.mock import patch

from firebase_gallery_catalog import Unavailable
from firebase_gallery_projection import token
from firebase_gallery_render_guest import make_gallery_wsgi
from firebase_gallery_sources import PREFIX

STAMP = "2026-12-18T00:00:00Z"
SOURCE = "test_1"
IDENT = token("vector", SOURCE, STAMP)
PROFILE = b'{"shape":"Arrow","fill":-1,"outline":-2,"size":28,"stroke":1,"opacity":1}'


class Fake:
    prefix = PREFIX

    def transact(self, callback, *, read_only):
        assert read_only is True
        value, writes = callback("snapshot")
        assert not writes
        return value

    def read(self, transaction, *documents, mask):
        assert transaction == "snapshot"
        return [SimpleNamespace(fields={"enabled": True, "publicReadEnabled": True}) for _ in documents]


class GalleryTest(unittest.TestCase):
    def get(self, url):
        result = []
        payload, = make_gallery_wsgi(Fake())({"PATH_INFO": url, "REQUEST_METHOD": "GET"},
                                            lambda status, headers: result.extend([status, dict(headers)]))
        self.assertIn("no-store", result[1]["Cache-Control"])
        self.assertNotIn("Location", result[1])
        return (*result, payload)

    def test_catalog_preview_download_and_hiding(self):
        eligible = [{"sourceId": SOURCE, "publishedAt": STAMP}]
        with patch("firebase_gallery_render_guest.read_verified_sources",
                   return_value=(eligible, [], True, True)) as source, patch(
            "firebase_gallery_render_guest.package_selected_profile", return_value=PROFILE
        ) as package:
            root = "/api/expert/v2/gallery/"
            status, _, payload = self.get("/api/expert/v2/gallery-catalog")
            self.assertEqual(status, "200 OK")
            self.assertEqual(json.loads(payload), {"items": [{"id": IDENT, "type": "vector", "publishedAt": STAMP}]})
            self.assertEqual(self.get(root + IDENT + "/preview")[1]["Content-Type"], "image/svg+xml")
            self.assertEqual(self.get(root + IDENT + "/download.pointify")[2], PROFILE)
            package.assert_called_with(unittest.mock.ANY, "snapshot", {"sourceId": SOURCE,
                                       "publishedAt": STAMP, "kind": "vector"})
            source.return_value = ([], [], True, True)
            self.assertEqual(self.get(root + IDENT + "/preview")[0], "404 Not Found")
            self.assertEqual(self.get(root + IDENT + "/download.pointify")[0], "404 Not Found")
            self.assertEqual(json.loads(self.get("/api/expert/v2/gallery-catalog")[2]), {"items": []})

    def test_unproven_package_is_not_advertised(self):
        with patch("firebase_gallery_render_guest.read_verified_sources",
                   return_value=([{"sourceId": SOURCE, "publishedAt": STAMP}], [], True, True)), patch(
            "firebase_gallery_render_guest.package_selected_profile", side_effect=Unavailable
        ):
            self.assertEqual(self.get("/api/expert/v2/gallery-catalog")[0], "404 Not Found")
