import json
import unittest
from concurrent.futures import ThreadPoolExecutor
from threading import Event, Thread
from dataclasses import replace
from datetime import datetime, timedelta, timezone
from hashlib import sha256
from pathlib import Path
from tempfile import TemporaryDirectory
import io
from urllib.request import Request, urlopen
from urllib.error import HTTPError
from wsgiref.simple_server import make_server

from PIL import Image

from durable_publisher import DurableExpertPublisher, stamp
from expert_media_ingest import Principal, Reject
from expert_recipe import RecipeSpec
from expert_staging import Rendered
from firestore_server import Firestore, FirestoreError

PROJECT = "demo-pointify-expert-durable"
PIN = "a" * 64
SPEC = RecipeSpec(1, PIN, frozenset({(0, 5, 6, 7, 0), (1, 5, 6, 7, 8)}))
PNG, GIF = "image/png", "image/gif"

def render_fixture(mime):
    a = Image.new("RGBA", (8, 8))
    a.putpixel((1, 1), (255, 0, 0, 255))
    b = a.copy()
    b.putpixel((2, 1), (255, 0, 0, 255))
    data = io.BytesIO()
    if mime == GIF:
        a.save(data, format="GIF", save_all=True, append_images=[b], loop=0,
               duration=[150, 200], disposal=2, optimize=False, transparency=0)
    else:
        a.save(data, format="PNG")
    return data.getvalue()

class Renderer:
    def render(self, recipe, *, expected_model_sha256):
        assert expected_model_sha256 == PIN
        return Rendered(render_fixture(recipe.mime), 0.25, 0.5)

class PublisherTest(unittest.TestCase):
    def setUp(self):
        self.now = datetime.now(timezone.utc)
        self.db = Firestore(PROJECT, emulator=True)
        self.service = DurableExpertPublisher(self.db, SPEC, Renderer(), lambda: self.now)
        self.uid = self._testMethodName
        self.actor = Principal(self.uid, True)
        self.design, self.parent, self.legacy, self.publication, self.child, self.catalog = self.service.paths(self.uid, 1)
        ts = stamp(self.now)
        self.draft = dict(ownerUid=self.uid, slot="1", title="Pointer 1", description="", category="creative",
                          version=1, pointer=dict(shape="Arrow", fill=-1, outline=-2, size=32, stroke=1.0,
                                                  opacity=1.0, x=0.2, y=0.3), hasImage=False, status="draft",
                          rating=0, createdAt=ts, updatedAt=ts)
        self.seed(("config", "community"), {"enabled": True, "writesEnabled": True, "publicReadEnabled": True})
        self.seed(("config", "expertMedia"), {"enabled": True, "publicReadEnabled": True, "pilotUids": [self.uid]})
        self.seed(self.parent, self.draft)
    def seed(self, path, fields):
        self.db.transact(lambda _: (None, [self.db.write(path, fields)]))
    def read(self, *paths):
        return self.db.transact(lambda tx: (self.db.read(tx, *paths), []), read_only=True)
    def generate(self, gif=True):
        wire = dict(version=1, slot=1, format=int(gif), subject=5, style=6, palette=7, motion=8 if gif else 0,
                    seed=42, confirmed=True)
        return self.service.generate(self.actor, wire=json.dumps(wire).encode("ascii"))
    def publish(self, review, actor=None, **changes):
        params = dict(receipt=review.receipt, reviewed_sha256=review.media["sha256"], confirmed=True) | changes
        return self.service.publish(actor or self.actor, **params)
    def test_atomic_four_record_gif_publish_keeps_exact_bytes_and_is_idempotent(self):
        review = self.generate()
        # A new process instance uses durable private state.
        self.service = DurableExpertPublisher(self.db, SPEC, Renderer(), lambda: self.now)
        self.assertEqual(self.service.preview(self.actor, receipt=review.receipt).media, review.media)
        self.assertEqual(self.publish(review), self.design)
        ticket = ("expertStages", self.service.receipt_id(review.receipt))
        hidden, parent, child, catalog, consumed = self.read(self.parent, self.publication, self.child, self.catalog, ticket)
        self.assertEqual(hidden.fields["status"], "hidden")
        self.assertEqual(parent.fields["status"], "published")
        self.assertEqual(parent.fields["pointer"]["x"], .25)
        self.assertEqual(child.fields["payload"], review.media["payload"])
        self.assertEqual(child.fields["cycleMs"], 350)
        self.assertEqual(catalog.fields["mime"], GIF)
        self.assertEqual(consumed.fields["state"], "consumed")
        self.assertNotIn("media", consumed.fields)
        self.assertNotIn(review.receipt, repr(consumed.fields))
        self.assertEqual(self.publish(review), self.design)
        self.assertEqual(self.read(self.parent, self.publication, self.child, self.catalog, ticket),
                         [hidden, parent, child, catalog, consumed])
    def test_cross_owner_expired_and_wrong_hash_are_noop(self):
        review = self.generate(gif=False)
        with self.assertRaises(Reject):
            self.service.preview(Principal("bob", True), receipt=review.receipt)
        with self.assertRaises(Reject):
            self.publish(review, actor=Principal("bob", True))
        with self.assertRaises(Reject):
            self.publish(review, reviewed_sha256="1" * 64)
        self.now += timedelta(minutes=15)
        with self.assertRaises(Reject):
            self.publish(review)
        parent, child, catalog = self.read(self.parent, self.child, self.catalog)
        self.assertEqual(parent.fields["status"], "draft")
        self.assertIsNone(child)
        self.assertIsNone(catalog)
    def test_reject_stale_draft_and_new_legacy_icon_rollback_everything(self):
        review = self.generate()
        self.seed(self.legacy, {"png": render_fixture(PNG)})
        with self.assertRaises(Reject):
            self.publish(review)
        self.db.transact(lambda _: (None, [{"delete": self.db.path(self.legacy)}]))
        self.seed(self.parent, self.draft | {"category": "minimal"})
        with self.assertRaises(Reject):
            self.publish(review)
        parent, child, catalog = self.read(self.parent, self.child, self.catalog)
        self.assertEqual(parent.fields["status"], "draft")
        self.assertIsNone(child)
        self.assertIsNone(catalog)
    def test_concurrent_retry_commits_once(self):
        review = self.generate()
        with ThreadPoolExecutor(max_workers=2) as pool:
            results = list(pool.map(lambda _: self.publish(review), range(2)))
        self.assertEqual(results, [self.design, self.design])
    def test_trusted_feed_hides_canonical_held_rows_and_cursor_can_advance(self):
        from expert_catalog import PublicExpertCatalog
        self.publish(self.generate())
        catalog = PublicExpertCatalog(self.db, b"A" * 32, lambda: self.now)
        page = catalog.page(limit=1, category="creative")
        self.assertEqual(page["items"][0]["id"], self.design)
        self.assertNotIn("payload", page["items"][0])
        cursor = page["nextCursor"]
        self.assertNotIn(self.design, cursor)
        with self.assertRaises(Reject):
            catalog.page(limit=1, category="dex", cursor=cursor)
        with self.assertRaises(Reject):
            catalog.page(limit=1, category="creative", cursor=cursor[:-3] + "111")
        self.assertFalse(catalog.page(limit=1, category="creative", cursor=cursor)["items"])
        self.seed(("members", self.uid), {"accountDeletionHold": True})
        self.assertEqual(catalog.page(limit=20, category="creative")["items"], [])

    def test_owner_hide_retracts_public_row_and_media(self):
        review = self.generate(gif=False)
        self.publish(review)
        with self.assertRaises(Reject):
            self.service.hide(Principal("bob", True), slot=1, confirmed=True)
        self.assertEqual(self.service.hide(self.actor, slot=1, confirmed=True), self.design)
        self.assertEqual(self.service.hide(self.actor, slot=1, confirmed=True), self.design)
        parent, reservation, child, catalog = self.read(self.publication, self.parent, self.child, self.catalog)
        self.assertEqual(parent.fields["status"], "hidden")
        self.assertEqual(reservation.fields["status"], "hidden")
        self.assertIsNone(child)
        self.assertIsNone(catalog)

    def test_generation_worker_lease_prevents_duplicate_render_and_recovers_failure(self):
        started, unblock = Event(), Event()

        class BrokenRenderer:
            def render(self, *args, **kwargs):
                started.set()
                assert unblock.wait(10)
                raise ValueError("simulated renderer failure")

        self.service.renderer = BrokenRenderer()
        with ThreadPoolExecutor(max_workers=1) as pool:
            first = pool.submit(self.generate)
            try:
                self.assertTrue(started.wait(10))
                with self.assertRaisesRegex(Reject, "review already pending"):
                    self.generate()
            finally:
                unblock.set()
            with self.assertRaisesRegex(ValueError, "simulated"):
                first.result(timeout=10)
        self.service.renderer = Renderer()
        self.assertEqual(self.publish(self.generate()), self.design)

    def test_authenticated_http_recipe_to_guest_feed_against_firestore(self):
        from http_gateway import create_gateway
        from expert_catalog import PublicExpertCatalog
        from base64 import b64decode

        # Transport shape + durable Firestore are real. Verifier is an isolated fixture.
        def verify(token):
            if token == "fixture.owner.token":
                return {"uid": self.uid, "email_verified": True}
            raise ValueError("fixture rejects")

        catalog = PublicExpertCatalog(self.db, b"C" * 32, lambda: self.now)
        with make_server("127.0.0.1", 0, create_gateway(self.service, catalog, verify)) as server:
            worker = Thread(target=server.serve_forever, daemon=True)
            worker.start()
            def post(path, payload, token=None):
                headers = {"Content-Type": "application/json"}
                if token:
                    headers["Authorization"] = "Bearer " + token
                target = f"http://127.0.0.1:{server.server_port}/v1/community/expert/{path}"
                req = Request(target, data=json.dumps(payload).encode("ascii"), headers=headers)
                with urlopen(req, timeout=15) as response:
                    self.assertEqual(response.headers.get("Cache-Control"), "no-store")
                    return json.load(response)
            auth = "fixture.owner.token"
            body = dict(version=1, slot=1, format=1, subject=5, style=6, palette=7, motion=8, seed=42, confirmed=True)
            try:
                with self.assertRaises(HTTPError) as no_auth:
                    post("generate", body)
                self.assertEqual(no_auth.exception.code, 401)
                with self.assertRaises(HTTPError) as wrong_doc:
                    post("generate", body | {"payload": "nothing"}, auth)
                self.assertEqual(wrong_doc.exception.code, 409)
                review = post("generate", body, auth)
                self.assertEqual(post("preview", {"receipt": review["receipt"]}, auth), review)
                self.assertEqual(b64decode(review["media"]["payload"]), render_fixture(GIF))
                self.assertEqual(post("catalog", {"order": "newest", "limit": 20})["items"], [])
                post("cancel", {"receipt": review["receipt"]}, auth)
                review = post("generate", body, auth)
                published = post("publish", {"receipt": review["receipt"], "confirmed": True,
                                             "reviewedSha256": review["media"]["sha256"]}, auth)
                self.assertEqual(published["designId"], self.design)
                public = post("catalog", {"order": "newest", "limit": 20})["items"]
                self.assertEqual(public[0]["id"], self.design)
                self.assertFalse(any(field in public[0] for field in ("payload", "receipt", "seed", "modelSha256")))
            finally:
                server.shutdown()
                worker.join(timeout=10)

    def test_owner_hold_after_generation_denies_publish_and_preview(self):
        review = self.generate()
        self.seed(("members", self.uid), {"accountDeletionHold": True})
        with self.assertRaises(Reject):
            self.service.preview(self.actor, receipt=review.receipt)
        with self.assertRaises(Reject):
            self.publish(review)
        self.assertEqual(self.read(self.child, self.catalog), [None, None])
