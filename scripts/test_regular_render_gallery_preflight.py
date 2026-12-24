from base64 import b64encode
import hashlib
from io import BytesIO
from email.message import Message
import json
import unittest
from unittest.mock import patch
from urllib.error import URLError

from firebase_gallery_catalog import Unavailable
from regular_render_gallery_preflight import prepare_regular_event as prepare_current_regular_gallery_event
import regular_render_gallery_preflight as client

ID = "a" * 64
PNG = b"exact saved fixture png"
PROFILE = b"exact saved fixture profile"
CURRENT = {"visibility": "current", "pngSha256": hashlib.sha256(PNG).hexdigest(),
           "profileSha256": hashlib.sha256(PROFILE).hexdigest()}
RETIRED = {"visibility": "retired"}
ASSETS = CURRENT | {"pngBase64": b64encode(PNG).decode(), "profileBase64": b64encode(PROFILE).decode()}
STEM = "cursor-" + "d" * 64
DESCRIPTOR = {"kind": "vector", "stem": STEM, "caption": "Vector",
              "publishedAt": "2026-01-01T00:00:01.000000000Z"}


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
    def prepare(self, replies):
        requests, audiences = [], []
        outstanding = iter(replies)

        def open_request(req, timeout):
            requests.append(req)
            self.assertEqual(10 if req.full_url == client.ASSETS_ENDPOINT else 4, timeout)
            item = next(outstanding)
            if isinstance(item, Exception):
                raise item
            if isinstance(item, Reply):
                return item
            reply = Reply(item)
            reply.url = req.full_url
            return reply

        def token(audience):
            audiences.append(audience)
            return "fixture.header.signature"

        with patch.object(client, "build_opener") as opener:
            opener.return_value.open.side_effect = open_request
            result = prepare_current_regular_gallery_event(ID, token)
        return result, requests, audiences, opener

    def test_prepare_fetches_both_exact_assets_then_rechecks_before_packaging(self):
        result, requests, audiences, opener = self.prepare([CURRENT, ASSETS, CURRENT])
        self.assertEqual(("current", PNG, PROFILE), (result.action, result.png, result.profile))
        self.assertEqual({STEM + ".png": PNG, STEM + ".pointify": PROFILE}, result.release_assets_for(STEM))
        self.assertEqual([client.AUDIENCE] * 3, audiences)
        self.assertEqual([client.PROOF_ENDPOINT, client.ASSETS_ENDPOINT, client.PROOF_ENDPOINT],
                         [req.full_url for req in requests])
        for req in requests:
            self.assertEqual("POST", req.get_method())
            self.assertEqual({"stableId": ID}, json.loads(req.data))
        self.assertTrue(all(call.args[0].proxies == {} for call in opener.call_args_list))
        self.assertTrue(all(call.args[1].redirect_request(None, None, None, None, None, None) is None
                            for call in opener.call_args_list))
        with self.assertRaises(Unavailable):
            result.release_assets_for(ID)

    def test_retired_invalidates_without_loading_or_reusing_assets(self):
        initial, requests, _, _ = self.prepare([RETIRED])
        self.assertEqual(1, len(requests))
        final, _, _, _ = self.prepare([CURRENT, ASSETS, RETIRED])
        for result in (initial, final):
            self.assertEqual(("invalidate", None, None), (result.action, result.png, result.profile))
            with self.assertRaises(Unavailable):
                result.release_assets_for(STEM)

    def test_unknown_missing_tampered_and_changed_candidates_do_not_prepare(self):
        invalid = [
            [CURRENT, CURRENT],
            [CURRENT, ASSETS | {"profileBase64": b64encode(b"wrong").decode()}],
            [CURRENT, ASSETS | {"pngBase64": b64encode(b"wrong").decode()}],
            [CURRENT, ASSETS | {"profileBase64": "!broken!"}],
            [CURRENT, ASSETS | {"profileBase64": "a" * (client.PROFILE_BYTES_CAP * 2)}],
            [CURRENT, ASSETS, CURRENT | {"pngSha256": "b" * 64}],
            [CURRENT, RETIRED, CURRENT],
            [{"visibility": "unknown"}],
            [b"x" * (client.BODY_CAP + 1)],
            [CURRENT, b"x" * (client.ASSETS_BODY_CAP + 1)],
            [URLError("fixture timeout")],
        ]
        for replies in invalid:
            with self.assertRaises(Unavailable):
                self.prepare(replies)

    def test_deployed_emitter_wire_layout_and_strict_rejection(self):
        # Exact #462 Render current/asset wire shape, including an optional reviewed alias.
        for descriptor in (DESCRIPTOR, DESCRIPTOR | {"creatorAlias": "b" * 32}):
            emitted = ASSETS | {"descriptor": descriptor}
            result, _, _, _ = self.prepare([CURRENT, emitted, CURRENT])
            self.assertEqual(("current", PNG, PROFILE), (result.action, result.png, result.profile))
            self.assertFalse(hasattr(result, "descriptor"))
        malformed = [
            ASSETS | {"descriptor": DESCRIPTOR, "stem": STEM},
            ASSETS | {"descriptor": DESCRIPTOR | {"uid": "not public"}},
            ASSETS | {"descriptor": DESCRIPTOR | {"caption": "not whitelisted"}},
            ASSETS | {"descriptor": DESCRIPTOR | {"publishedAt": "2026-02-30T00:00:01.000000000Z"}},
            ASSETS | {"descriptor": DESCRIPTOR | {"creatorAlias": None}},
            ASSETS | {"descriptor": DESCRIPTOR | {"creatorAlias": "X" * 32}},
            ASSETS | {"descriptor": None},
            RETIRED | {"descriptor": DESCRIPTOR},
            json.dumps(ASSETS | {"descriptor": DESCRIPTOR}).replace(
                '"caption": "Vector"', '"caption": "Vector", "caption": "Vector"'
            ).encode(),
        ]
        for emitted in malformed:
            with self.assertRaises(Unavailable):
                self.prepare([CURRENT, emitted, CURRENT])

    def test_response_from_different_route_never_supplies_authority(self):
        reply = Reply(RETIRED)
        reply.url = "https://different.invalid/"
        with self.assertRaises(Unavailable):
            self.prepare([reply])


class IncrementalPlanTests(unittest.TestCase):
    def setUp(self):
        self.stem = "cursor-" + hashlib.sha256(("pointify-regular-descriptor-stem-v1\n" + ID).encode("ascii")).hexdigest()
        self.descriptor = DESCRIPTOR | {"stem": self.stem}
        self.wire = ASSETS | {"descriptor": self.descriptor}
        commitment = {"descriptor": self.descriptor, "pngSha256": CURRENT["pngSha256"],
                      "profileSha256": CURRENT["profileSha256"]}
        self.revision = hashlib.sha256(json.dumps(commitment, sort_keys=True, separators=(",", ":")).encode("ascii")).hexdigest()
        self.event = {"schema": 1, "kind": "regular", "wake": ID, "revision": self.revision}
        self.unrelated = {"cursor-" + "b" * 64 + ".png": (7, 5, "c" * 64),
                          "cursor-" + "b" * 64 + ".pointify": (8, 6, "d" * 64)}

    def plan(self, *, envelope=None, captured=None, fresh=None, inventory=None, ledger=None):
        return client.plan_incremental_regular(
            self.event if envelope is None else envelope,
            self.wire if captured is None else captured,
            self.wire if fresh is None else fresh,
            self.unrelated if inventory is None else inventory,
            self.unrelated if ledger is None else ledger,
        )

    def test_only_exact_pair_is_planned_and_unrelated_inventory_is_unchanged(self):
        before = dict(self.unrelated)
        plan = self.plan()
        self.assertEqual((self.stem, self.revision), (plan.stem, plan.revision))
        self.assertEqual({self.stem + ".png": PNG, self.stem + ".pointify": PROFILE}, dict(plan.uploads))
        self.assertEqual(before, dict(plan.baseline))
        self.assertEqual(before, self.unrelated)
        self.assertNotIn(ID, repr(plan))

    def test_exact_existing_pair_is_noop_and_exact_partial_pair_resumes(self):
        first = self.unrelated | {self.stem + ".png": (9, len(PNG), CURRENT["pngSha256"])}
        self.assertEqual(((self.stem + ".pointify", PROFILE),), self.plan(inventory=first).uploads)
        complete = first | {self.stem + ".pointify": (10, len(PROFILE), CURRENT["profileSha256"])}
        self.assertEqual((), self.plan(inventory=complete).uploads)
        self.assertEqual(complete, dict(self.plan(inventory=complete).baseline))

    def test_conflicting_inventory_or_ledger_never_plans_overwrite_or_delete(self):
        for inventory, ledger in (
            (self.unrelated | {self.stem + ".png": (9, len(PNG), "f" * 64)}, self.unrelated),
            ({}, self.unrelated),
            (self.unrelated | {self.stem + ".png": (7, len(PNG), CURRENT["pngSha256"])}, self.unrelated),
        ):
            with self.subTest(inventory=inventory), self.assertRaises(Unavailable):
                self.plan(inventory=inventory, ledger=ledger)

    def test_old_wake_wrong_revision_cross_stem_retired_or_changed_bytes_fail_closed(self):
        for envelope, captured, fresh in (
            ({"wake": ID}, self.wire, self.wire),
            (self.event | {"revision": "f" * 64}, self.wire, self.wire),
            (self.event | {"kind": "expert-event"}, self.wire, self.wire),
            (self.event, self.wire, RETIRED),
            (self.event, self.wire | {"descriptor": DESCRIPTOR}, self.wire),
            (self.event, self.wire, self.wire | {"pngBase64": b64encode(b"changed").decode()}),
            (self.event, self.wire, self.wire | {"descriptor": self.descriptor | {"creatorAlias": "b" * 32}}),
        ):
            with self.subTest(envelope=envelope), self.assertRaises(Unavailable):
                self.plan(envelope=envelope, captured=captured, fresh=fresh)
