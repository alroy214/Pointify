import unittest
from unittest.mock import patch
from urllib.error import HTTPError
import firebase_gallery_catalog as catalog

def fields(kind, published):
    return {"kind": {"stringValue": kind}, "publishedAt": {"timestampValue": published}}

class DirectGalleryTest(unittest.TestCase):
    def test_top_three_mixed_types_with_denied_entry(self):
        ids = [str(i) * 64 for i in range(5)]
        rows = dict(zip(ids, [fields("vector", "2026-01-04T00:00:00Z"), None,
                             fields("expert", "2026-01-02T00:00:00Z"),
                             fields("vector", "2026-01-01T00:00:00Z"),
                             fields("expert", "2026-01-03T00:00:00Z")]))
        def read(path, optional=False):
            if path == "communityGalleryCandidates/latest":
                return {"schema": {"integerValue": "1"},
                        "ids": {"arrayValue": {"values": [{"stringValue": i} for i in ids]}}}
            self.assertTrue(optional)
            self.assertTrue(path.startswith("communityGalleryEntries/"))
            return rows[path.split("/")[-1]]
        self.assertEqual([ids[0], ids[4], ids[2]], [r["id"] for r in catalog.latest(read)])

    def test_hidden_entry_becomes_unavailable_without_a_fake_empty_catalog(self):
        ident = "a" * 64
        state = {"active": True}
        def read(path, optional=False):
            if path == "communityGalleryCandidates/latest":
                return {"schema": {"integerValue": "1"},
                        "ids": {"arrayValue": {"values": [{"stringValue": ident}]}}}
            self.assertTrue(optional)
            return fields("vector", "2026-01-01T00:00:00Z") if state["active"] else None
        self.assertEqual(1, len(catalog.latest(read)))
        state["active"] = False
        with self.assertRaises(catalog.Unavailable):
            catalog.latest(read)

    def test_denied_index_never_calls_another_host(self):
        error = HTTPError(catalog.ROOT, 403, "Denied", None, None)
        with patch("urllib.request.OpenerDirector.open", side_effect=error) as request:
            with self.assertRaises(catalog.Unavailable):
                catalog.latest()
        (call,) = request.call_args_list
        self.assertEqual(catalog.ROOT + "communityGalleryCandidates/latest", call.args[0].full_url)
        self.assertFalse(call.args[0].has_header("Authorization"))

    def test_empty_index_is_not_an_access_error(self):
        self.assertEqual([], catalog.latest(lambda _: {"schema":{"integerValue":"1"},"ids":{"arrayValue":{}}}))
