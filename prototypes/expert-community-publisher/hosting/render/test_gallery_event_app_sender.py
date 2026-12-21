"""Exercise both committed wake kinds through the existing App transport."""
import json
import unittest
from unittest.mock import patch

from gallery_event_app_sender import DISPATCH, INSTALL, REPOSITORY, REPO_ID, make_gallery_event_sender


class FakeResponse:
    def __init__(self, url, status, data=None):
        self.url = url
        self.status = status
        self.data = data

    def geturl(self):
        return self.url

    def read(self, size):
        return json.dumps(self.data).encode()[:size]

    def __enter__(self):
        return self

    def __exit__(self, *_):
        return False


class GalleryEventAppSenderTest(unittest.TestCase):
    def test_existing_app_dispatch_accepts_both_kinds_without_exporting_metadata(self):
        requests = []

        def transport(request, timeout):
            requests.append((request.full_url, timeout, json.loads(request.data)))
            if request.full_url == INSTALL:
                return FakeResponse(INSTALL, 201, {
                    "permissions": {"actions": "write"},
                    "repositories": [{"id": REPO_ID, "full_name": REPOSITORY}],
                    "token": "ghs_fixture_opaque_token_only",
                })
            return FakeResponse(DISPATCH, 204)

        with patch("gallery_event_app_sender.jwt.encode", return_value="fixture-only"):
            send = make_gallery_event_sender(open_request=transport, load_key=lambda: b"fixture")
            self.assertFalse(send({"kind": "other", "stableId": "a" * 64}))
            self.assertFalse(send({"kind": "expert-event", "stableId": "a" * 64, "owner": "fixture"}))
            self.assertFalse(send({"kind": "expert-event", "stableId": "not-an-opaque-wake"}))
            self.assertEqual([], requests)
            for kind, marker in (("regular", "b"), ("expert-event", "c")):
                self.assertTrue(send({"kind": kind, "stableId": marker * 64}))
        install = (INSTALL, 4, {"repository_ids": [REPO_ID], "permissions": {"actions": "write"}})
        self.assertEqual([install, (DISPATCH, 4, {"ref": "main", "inputs": {"wake": "b" * 64}}),
                          install, (DISPATCH, 4, {"ref": "main", "inputs": {"wake": "c" * 64}})], requests)
