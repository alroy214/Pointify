"""Real loopback-emulator tests. All rows are synthetic and scoped to demo only."""
from hashlib import sha256
from io import BytesIO
import os
from unittest.mock import patch
import unittest

from PIL import Image

from firebase_gallery_vector import Unavailable
from firestore_server import FirestoreError
from regular_firestore_wire_demo import (
    HOST, PROJECT, _Loopback, _paths, finalize_first_publication, read_committed_regular_png,
)


def png_fixture(_record, *, trusted_revision):
    assert len(trusted_revision) == 64
    image = Image.new("RGBA", (100, 100))
    image.paste("white", (15, 12, 20, 26))
    buf = BytesIO()
    image.save(buf, format="PNG")
    return buf.getvalue()


class LoopbackBoundaryTests(unittest.TestCase):
    def test_default_off_and_nondemo_endpoints_refuse_network(self):
        with patch.dict(os.environ, {"FIRESTORE_EMULATOR_HOST": HOST, "GCLOUD_PROJECT": PROJECT}):
            with self.assertRaises(Unavailable):
                _Loopback(False)
        scenarios = [("firestore.googleapis.com:443", PROJECT), (HOST, "pointify-community-preview")]
        for host, project in scenarios:
            with patch.dict(os.environ, {"FIRESTORE_EMULATOR_HOST": host, "GCLOUD_PROJECT": project}):
                with self.assertRaises(Unavailable):
                    _Loopback(True)


class FirestoreWireTests(unittest.TestCase):
    def setUp(self):
        # Missing/malformed loopback configuration is an error, never a skip.
        self.db = _Loopback(True)
        self.op = sha256(("operation-" + self.id()).encode()).hexdigest()
        self.key = sha256(("publication-" + self.id()).encode()).hexdigest()
        self.paths = _paths(self.op, self.key)
        self.incarnation = "3" * 64
        self.source = {
            "version": 1, "status": "published", "hasImage": False,
            "pointer": {"shape": "Arrow", "fill": -1, "outline": -16777216,
                        "size": 24, "stroke": 1, "opacity": .9, "x": .25, "y": .3},
        }
        self.fence = {"incarnation": self.incarnation, "authGeneration": 1,
                      "ownerVisible": True, "erasureClear": True}
        self._seed(
            (self.paths.work, {"publicationKey": self.key, "incarnation": self.incarnation, "authGeneration": 1}),
            (self.paths.source, self.source), (self.paths.fence, self.fence),
            creates=True,
        )

    def _seed(self, *entries, creates=None):
        self.db.request("POST", ":commit", {"writes": [
            self.db.write(path, value, exists=False if creates else None) for path, value in entries
        ]})

    def _read(self, *paths):
        return self.db.transact(
            lambda tx: (self.db.read(tx, *paths, require_complete=True), []), read_only=True,
        )

    def _current_group(self):
        return self._read(self.paths.final, self.paths.pointer, self.paths.sidecar)

    def _finalize(self, renderer=png_fixture, operation=None):
        return finalize_first_publication(operation=operation or self.op, publication=self.key,
                                          render_png=renderer, debug_enabled=True)

    def test_exact_commit_metadata_and_idempotent_read(self):
        def render(record, *, trusted_revision):
            self.assertEqual(self._current_group(), [None, None, None])
            return png_fixture(record, trusted_revision=trusted_revision)

        self.assertTrue(self._finalize(render))
        ready, pointer, sidecar = original = self._current_group()
        self.assertTrue(ready.version)
        self.assertEqual(ready.version, pointer.version)
        self.assertEqual(ready.version, sidecar.version)
        png = read_committed_regular_png(operation=self.op, publication=self.key, debug_enabled=True)
        self.assertEqual(png, png_fixture({}, trusted_revision=self.incarnation))
        self.assertFalse(self._finalize())
        self.assertEqual(self._current_group(), original)

    def test_hide_after_render_begins_does_not_create_publication(self):
        def render(record, *, trusted_revision):
            self._seed((self.paths.source, self.source | {"status": "hidden"}))
            return png_fixture(record, trusted_revision=trusted_revision)

        with self.assertRaises(Unavailable):
            self._finalize(render)
        self.assertEqual(self._current_group(), [None, None, None])

    def test_superseding_publication_with_same_pixels_blocks_old_work(self):
        next_op = "8" * 64
        next_incarnation = "9" * 64
        next_paths = _paths(next_op, self.key)

        def render(record, *, trusted_revision):
            self._seed(
                (next_paths.work, {"publicationKey": self.key, "incarnation": next_incarnation, "authGeneration": 1}),
                (self.paths.fence, self.fence | {"incarnation": next_incarnation}),
            )
            return png_fixture(record, trusted_revision=trusted_revision)

        with self.assertRaises(Unavailable):
            self._finalize(render)
        self.assertEqual(self._current_group(), [None, None, None])
        self.assertTrue(self._finalize(operation=next_op))
        with self.assertRaises(Unavailable):
            read_committed_regular_png(operation=self.op, publication=self.key, debug_enabled=True)
        self.assertEqual(
            read_committed_regular_png(operation=next_op, publication=self.key, debug_enabled=True),
            png_fixture({}, trusted_revision=self.incarnation),
        )

    def test_partial_and_server_precondition_failures_do_not_expose_pointer(self):
        self._seed((self.paths.sidecar, {"fixture": True}), creates=True)
        with self.assertRaises(Unavailable):
            self._finalize()
        final, pointer, _ = self._current_group()
        self.assertIsNone(final)
        self.assertIsNone(pointer)

        # Exercise Firestore's real atomic exists=false collision, not just the planner.
        tx = self.db.request("POST", ":beginTransaction", {"options": {"readWrite": {}}})["transaction"]
        with self.assertRaises(FirestoreError):
            self.db.request("POST", ":commit", {"transaction": tx, "writes": [
                self.db.write(self.paths.pointer, {"fixture": True}, exists=False),
                self.db.write(self.paths.sidecar, {"fixture": True}, exists=False),
            ]})
        self.assertIsNone(self._read(self.paths.pointer)[0])


if __name__ == "__main__":
    unittest.main()
