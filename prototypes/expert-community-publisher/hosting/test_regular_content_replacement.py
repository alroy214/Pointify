"""Offline acceptance for same-slot Regular replacement and live stable asset proof."""
from io import BytesIO
import unittest

from PIL import Image
from firestore_server import Document, Timestamp, decode_fields, native_erasure_operation_path
from regular_content_replacement import (
    HEADS, ReplacementConflict, prepare_replacement_delivery, replace_regular_content,
)
from regular_firestore_contract import read_trusted_regular_stable_assets
from firebase_gallery_vector import Unavailable
from test_regular_gallery_delivery import ACTOR, AT, INCARNATION, UID, FirestoreFixture, invoke


class ReplacementFixture(FirestoreFixture):
    def transact(self, callback, *, read_only=False):
        value, writes = callback("fixture")
        if not writes:
            return value
        assert not read_only
        commit = f"2026-12-20T00:00:08.{len(self.commits):03}Z"
        changes = {}
        for write in writes:
            raw, expected = write["update"], write["currentDocument"]
            path = tuple(raw["name"].split("/documents/", 1)[1].split("/"))
            old = self.rows.get(path)
            assert expected == ({"exists": False} if old is None else {"updateTime": old.version})
            data = decode_fields(raw["fields"])
            if write.get("updateMask"):
                assert write["updateMask"] == {"fieldPaths": ["pointer"]}
                data = old.fields | data
            for transform in write.get("updateTransforms", []):
                assert transform["setToServerValue"] == "REQUEST_TIME"
                data[transform["fieldPath"]] = Timestamp(commit)
            changes[path] = Document(commit, data)
        self.rows.update(changes)
        self.commits.append(changes)
        return value


def new_png(record, *, trusted_revision):
    assert len(trusted_revision) == 64 and record["pointer"]["fill"] == -65536
    frame = Image.new("RGBA", (100, 100))
    frame.paste("red", (15, 12, 20, 26))
    buffer = BytesIO()
    frame.save(buffer, format="PNG")
    return buffer.getvalue()


class ReplacementAcceptance(unittest.TestCase):
    def setUp(self):
        self.db = ReplacementFixture()
        self.assertEqual("200 OK", invoke(self.db, lambda _: True, "finalize")[0])
        self.stable = next(row.fields["stableId"] for path, row in self.db.rows.items()
                           if path[0] == "regularGalleryStableSlots")
        self.original = self.db.rows[self.db.marker]
        self.pointer = self.original.fields["pointer"] | {"fill": -65536}

    def replace(self, *, request="c" * 64, render=new_png, apply=True):
        return replace_regular_content(
            self.db, ACTOR, slot=1, incarnation_hint=INCARNATION,
            expected_revision=AT, request_id=request, pointer=self.pointer, render_png=render, apply=apply,
        )

    def test_same_stable_path_original_until_atomic_commit_then_new_guest_assets(self):
        old = read_trusted_regular_stable_assets(self.db, self.stable, enabled=True)
        self.assertEqual("reviewed", self.replace(apply=False).state)
        self.assertEqual(old, read_trusted_regular_stable_assets(self.db, self.stable, enabled=True))
        applied = self.replace()
        self.assertEqual(("applied", self.stable), (applied.state, applied.stable_id))
        current = self.db.rows[self.db.marker]
        self.assertEqual(self.original.fields["createdAt"], current.fields["createdAt"])
        self.assertEqual(self.original.fields["publishedAt"], current.fields["publishedAt"])
        self.assertEqual(self.original.fields["slot"], current.fields["slot"])
        fresh = read_trusted_regular_stable_assets(self.db, self.stable, enabled=True)
        self.assertNotEqual(old["png"], fresh["png"])
        self.assertNotEqual(old["profile"], fresh["profile"])
        self.assertFalse(any(path[0] == "designs" and path != self.db.marker for path in self.db.rows))
        count = len(self.db.commits)
        self.assertEqual("already_applied", self.replace().state)
        self.assertEqual(count, len(self.db.commits))
        with self.assertRaises(ReplacementConflict):
            self.replace(request="f" * 64)
        head = self.db.rows[(HEADS, self.stable)]
        stable = self.db.transact(lambda tx: prepare_replacement_delivery(
            self.db, tx, ACTOR, slot=1, incarnation_hint=INCARNATION,
            operation=head.fields["operationId"], enabled=True,
        ))
        self.assertEqual(self.stable, stable)
        with self.assertRaises(ReplacementConflict):
            prepare_replacement_delivery(
                self.db, "fixture", ACTOR, slot=1, incarnation_hint=INCARNATION,
                operation="a" * 64, enabled=True,
            )

    def test_hide_or_erasure_wins_between_render_and_commit(self):
        count = len(self.db.commits)
        def losing_render(*args, **kwargs):
            self.db.hide()
            return new_png(*args, **kwargs)
        with self.assertRaises(Unavailable):
            self.replace(render=losing_render)
        self.assertEqual(count, len(self.db.commits))
        self.assertEqual("hidden", self.db.rows[self.db.marker].fields["status"])
        self.db.rows[self.db.marker] = self.original

        def erasing_render(*args, **kwargs):
            self.db.rows[native_erasure_operation_path(UID)] = Document(AT, {"state": "requested"})
            return new_png(*args, **kwargs)
        with self.assertRaises(Unavailable):
            self.replace(render=erasing_render)
        self.assertEqual(count, len(self.db.commits))
