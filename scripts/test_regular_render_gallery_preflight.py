import hashlib
from io import BytesIO
from email.message import Message
import json
import unittest
from unittest.mock import patch
from urllib.error import URLError

from firebase_gallery_catalog import Unavailable
from prepare_current_operation_gallery import prepare_current_regular_gallery_event
import regular_render_gallery_preflight as client

ID = "a" * 64
PNG = b"exact saved fixture png"
PROFILE = b"exact saved fixture profile"
CURRENT = {"visibility": "current", "pngSha256": hashlib.sha256(PNG).hexdigest(),
           "profileSha256": hashlib.sha256(PROFILE).hexdigest()}
RETIRED = {"visibility": "retired"}


class Reply(BytesIO):
    status = 200
    url = client.PROOF_ENDPOINT

    def __init__(self, payload):
        super().__init__(payload if type(payload) is bytes else json.dumps(payload).encode())
        self.headers = Message()
        self.headers["Content-Type"] = "application/json"

    def geturl(self):
        return self.url


class RegularPreflightTests(unittest.TestCase):
    def prepare(self, replies, loader=None):
        requests, audiences = [], []
        outstanding = iter(replies)

        def open_request(req, timeout):
            requests.append(req)
            self.assertEqual(4, timeout)
            item = next(outstanding)
            if isinstance(item, Exception):
                raise item
            return item if isinstance(item, Reply) else Reply(item)

        def token(audience):
            audiences.append(audience)
            return "fixture.header.signature"

        with patch.object(client, "build_opener") as opener:
            opener.return_value.open.side_effect = open_request
            result = prepare_current_regular_gallery_event(ID, token, load_verified_assets=loader)
        return result, requests, audiences, opener

    def test_actual_review_entry_pins_origin_and_rechecks_exact_bytes(self):
        result, requests, audiences, opener = self.prepare([CURRENT, CURRENT], lambda *_: (PNG, PROFILE))
        self.assertEqual(("current", PNG, PROFILE), (result.action, result.png, result.profile))
        self.assertEqual([client.AUDIENCE] * 2, audiences)
        self.assertEqual(2, len(requests))
        for req in requests:
            self.assertEqual(client.PROOF_ENDPOINT, req.full_url)
            self.assertEqual("POST", req.get_method())
            self.assertEqual({"stableId": ID}, json.loads(req.data))
        self.assertTrue(all(call.args[0].proxies == {} for call in opener.call_args_list))
        self.assertTrue(all(call.args[1].redirect_request(None, None, None, None, None, None) is None
                            for call in opener.call_args_list))

    def test_retired_only_invalidates_even_after_asset_load(self):
        def no_load(*_):
            raise AssertionError("retired must never load cached media")

        for result, _, _, _ in [self.prepare([RETIRED], no_load),
                                self.prepare([CURRENT, RETIRED], lambda *_: (PNG, PROFILE))]:
            self.assertEqual(("invalidate", None, None), (result.action, result.png, result.profile))

    def test_unknown_or_mismatched_candidate_does_not_prepare(self):
        invalid = [
            ([CURRENT], None),
            ([CURRENT], lambda *_: (PNG, b"wrong profile")),
            ([CURRENT], lambda *_: (b"wrong png", PROFILE)),
            ([CURRENT, CURRENT | {"pngSha256": "b" * 64}], lambda *_: (PNG, PROFILE)),
            ([{"visibility": "unknown"}], None),
            ([b"x" * (client.BODY_CAP + 1)], None),
            ([URLError("fixture timeout")], None),
        ]
        for replies, loader in invalid:
            with self.assertRaises(Unavailable):
                self.prepare(replies, loader)

    def test_response_from_different_route_never_supplies_authority(self):
        reply = Reply(RETIRED)
        reply.url = "https://different.invalid/"
        with self.assertRaises(Unavailable):
            self.prepare([reply])
