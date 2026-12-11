"""Opt-in integration: actual Pointify model and loopback Firestore, not network publication."""
import json
import os
from pathlib import Path
import unittest

import test_durable_publisher as fixture
from durable_publisher import DurableExpertPublisher
from expert_media_ingest import Reject
from pointify_sprite_renderer import PointifySpriteRenderer, SPEC


@unittest.skipUnless(os.environ.get("POINTIFY_SPRITE_ASSETS") and os.environ.get("POINTIFY_SPRITE_NATIVE"),
                     "Provide the exact pinned test assets and trusted native library")
class CanonicalPointifyPublishTest(unittest.TestCase):
    setUp = fixture.PublisherTest.setUp
    seed = fixture.PublisherTest.seed
    read = fixture.PublisherTest.read
    publish = fixture.PublisherTest.publish

    @classmethod
    def setUpClass(cls):
        cls.renderer = PointifySpriteRenderer(
            Path(os.environ["POINTIFY_SPRITE_ASSETS"]), Path(os.environ["POINTIFY_SPRITE_NATIVE"]))

    def _check_publish(self, animated):
        self.service = DurableExpertPublisher(self.db, SPEC, self.renderer, lambda: self.now)
        payload = dict(version=1, slot=1, format=int(animated), subject=1, style=0, palette=0,
                       motion=int(animated), seed=42, confirmed=True)
        with self.assertRaises(Reject):
            self.service.generate(self.actor, wire=json.dumps(payload | {"file": "external.png"}).encode("ascii"))
        review = self.service.generate(self.actor, wire=json.dumps(payload).encode("ascii"))
        self.assertEqual(review.media["mime"], "image/gif" if animated else "image/png")
        self.assertEqual(review.media["canvasWidth"], 18)
        self.assertEqual(review.media["canvasHeight"], 18)
        self.assertGreater(review.media["frameCount"], 1 if animated else 0)
        with self.assertRaises(Reject):
            self.publish(review, reviewed_sha256="1" * 64)
        self.assertEqual(self.publish(review), self.design)
        child, = self.read(self.child)
        self.assertEqual(child.fields["payload"], review.media["payload"])

    def test_canonical_png_round_trip(self):
        self._check_publish(False)

    def test_canonical_gif_round_trip(self):
        self._check_publish(True)
