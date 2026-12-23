from hashlib import sha256
from io import BytesIO
import json
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from PIL import Image

from firestore_server import FirestoreError
from firebase_gallery_vector import Unavailable, vector_profile
import firebase_library_legacy_assets as migration


IDS = ("fake_owner_1", "fake_owner_2", "fake_owner_3")
CREATED = "2026-01-01T10:00:01Z"
VERSION = "2026-01-02T12:01:01Z"
DATED = "2026-01-01T10:00:03Z"


def png(_, *, trusted_revision):
    assert len(trusted_revision) == 64
    content = BytesIO()
    img = Image.new("RGBA", (100, 100), (0, 0, 0, 0))
    img.paste((20, 30, 40, 255), (25, 25, 75, 75))
    img.save(content, format="PNG")
    return content.getvalue()


class FakeDB:
    prefix = migration.PREFIX
    catalog_snapshot = False
    read_deadline = None

    def __init__(self):
        self.docs = {}
        self.commits = []
        self.tx = None

    def transact(self, run, *, read_only=False):
        self.tx = "read" if read_only else "write"
        result, writes = run(self.tx)
        assert not writes or not read_only
        if writes:
            self.commits.append(writes)
            for path, fields, exists in writes:
                assert not exists and path not in self.docs
                self.docs[path] = SimpleNamespace(fields=fields)
        return result

    def read(self, tx, *paths, require_complete):
        assert tx == self.tx and require_complete
        return tuple(self.docs.get(path) for path in paths)

    def write(self, path, fields, *, exists):
        assert self.tx == "write" and exists is False
        return path, fields, exists


def witness(db, tx, selector):
    assert tx == db.tx
    profile = vector_profile({"status": "published", "version": 1, "hasImage": False,
        "pointer": {"shape": "Arrow", "fill": -1, "outline": -16777216,
                    "opacity": 1, "size": 32, "stroke": 1, "x": 0, "y": 0}}, owner_visible=True)
    canonical = json.dumps(json.loads(profile), sort_keys=True, separators=(",", ":")).encode()
    return SimpleNamespace(source_id=selector, source_version=VERSION, source_create_time=CREATED,
                           published_at=DATED if selector == IDS[0] else None,
                           profile=canonical, profile_sha256=sha256(canonical).hexdigest())


class LegacyMigrationTest(unittest.TestCase):
    def test_three_immutable_assets_and_explicit_missing_dates_retry(self):
        db = FakeDB()
        self.assertEqual(3, migration.persist_reviewed_legacy_regular_batch(db, IDS, read_witness=witness, render_png=png))
        self.assertEqual([3], [len(batch) for batch in db.commits])
        for name, fields, exists in db.commits[0]:
            self.assertEqual(migration.COLLECTION, name[0])
            self.assertFalse(exists)
            self.assertEqual(VERSION, fields["sourceVersion"])
            self.assertNotIn("sourceId", fields)
        self.assertEqual(0, migration.persist_reviewed_legacy_regular_batch(db, IDS, read_witness=witness, render_png=png))
        def read(tx):
            return [migration.read_legacy_assets(db, tx, witness(db, tx, identifier)) for identifier in IDS], []
        dated, first, second = db.transact(read, read_only=True)
        self.assertEqual("2026-01-01T10:00:03.000000000Z", dated["descriptor"]["publishedAt"])
        self.assertIsNone(first["descriptor"]["publishedAt"])
        self.assertIsNone(second["descriptor"]["publishedAt"])
        self.assertNotEqual(first["descriptor"]["stem"], second["descriptor"]["stem"])

    def test_scope_and_stale_witness_abort_whole_batch(self):
        for identifiers in (IDS[:2], (*IDS, "fake_owner_4"), (IDS[0], IDS[1], IDS[1])):
            db = FakeDB()
            with self.assertRaises(Unavailable):
                migration.persist_reviewed_legacy_regular_batch(db, identifiers, read_witness=witness, render_png=png)
            self.assertEqual([], db.commits)
        for change in ("hidden", "version", "date"):
            db = FakeDB()
            def changed(db, tx, selector):
                value = witness(db, tx, selector)
                if tx == "write" and selector == IDS[2]:
                    if change == "hidden":
                        raise Unavailable()
                    if change == "version":
                        value.source_version = "2026-01-03T12:01:01Z"
                    else:
                        value.published_at = DATED
                return value
            with self.assertRaises(Unavailable):
                migration.persist_reviewed_legacy_regular_batch(db, IDS, read_witness=changed, render_png=png)
            self.assertEqual([], db.commits)

    def test_changed_or_conflicting_sidecar_is_never_returned_or_overwritten(self):
        db = FakeDB()
        migration.persist_reviewed_legacy_regular_batch(db, IDS, read_witness=witness, render_png=png)
        first_key = next(iter(db.docs))
        db.docs[first_key].fields["pngSha256"] = "0" * 64
        with self.assertRaises(Unavailable):
            migration.persist_reviewed_legacy_regular_batch(db, IDS, read_witness=witness, render_png=png)
        def read(tx):
            return migration.read_legacy_assets(db, tx, witness(db, tx, IDS[0])), []
        with self.assertRaises(Unavailable):
            db.transact(read, read_only=True)
        self.assertEqual(1, len(db.commits))

    def test_sidecar_read_diagnostics_are_fixed_and_never_write(self):
        for phase in ("input-invalid", "witness-invalid", "duplicate-path", "incomplete-batch",
                      "sidecar-missing", "sidecar-mismatch"):
            with self.subTest(phase=phase):
                db = FakeDB()
                if phase == "sidecar-mismatch":
                    migration.persist_reviewed_legacy_regular_batch(db, IDS, read_witness=witness, render_png=png)
                    db.docs[next(iter(db.docs))].fields["pngSha256"] = "0" * 64
                prior = len(db.commits)

                def read(tx):
                    value = witness(db, tx, IDS[0])
                    items = (value,)
                    if phase == "input-invalid":
                        items = ()
                    if phase == "witness-invalid":
                        value.profile_sha256 = "0" * 64
                    if phase == "duplicate-path":
                        items = (value, value)
                    if phase == "incomplete-batch":
                        db.read = lambda *_args, **_kw: ()
                    return migration.read_legacy_asset_batch(db, tx, items), []

                with self.assertLogs("gunicorn.error", level="WARNING") as output:
                    with self.assertRaises(Unavailable):
                        db.transact(read, read_only=True)
                self.assertEqual(["WARNING:gunicorn.error:regular-legacy-sidecar-proof phase=" + phase], output.output)
                self.assertEqual(prior, len(db.commits))

    def test_missing_sidecar_scope_is_measured_without_new_reads_or_writes(self):
        cases = (
            ("admission-unavailable", None, IDS),
            ("outside-approved-batch", IDS, ("fake_owner_4", IDS[1], IDS[2])),
            ("approved-current-set-different", IDS, IDS[:2]),
            ("approved-complete-batch-missing", IDS, IDS),
            ("approved-mixed-current", IDS, IDS),
        )
        for phase, approved, identifiers in cases:
            with self.subTest(phase=phase):
                db = FakeDB()
                if phase == "approved-mixed-current":
                    migration.persist_reviewed_legacy_regular_batch(db, IDS, read_witness=witness, render_png=png)
                    db.docs.pop(next(iter(db.docs)))
                prior = len(db.commits)
                original = db.read

                def read(tx):
                    rows = tuple(witness(db, tx, key) for key in identifiers)
                    return migration.read_legacy_asset_batch(db, tx, rows, approved_scope=approved), []

                with patch.object(db, "read", wraps=original) as reads:
                    with self.assertLogs("gunicorn.error", level="WARNING") as output:
                        with self.assertRaises(Unavailable):
                            db.transact(read, read_only=True)
                    reads.assert_called_once()
                expected = ["WARNING:gunicorn.error:regular-legacy-migration-scope phase=" + phase]
                if approved is not None:
                    missing = 1 if phase == "approved-mixed-current" else len(identifiers)
                    outside = 1 if phase == "outside-approved-batch" else 0
                    expected.append("WARNING:gunicorn.error:regular-legacy-sidecar-classification "
                                    f"witnessed={len(identifiers)} missing={missing} outside-approved={outside}")
                expected.append("WARNING:gunicorn.error:regular-legacy-sidecar-proof phase=sidecar-missing")
                self.assertEqual(expected, output.output)
                self.assertEqual(prior, len(db.commits))

    def test_classification_covers_both_bounded_batches_without_returning_or_writing(self):
        db = FakeDB()
        migration.persist_reviewed_legacy_regular_batch(db, IDS, read_witness=witness, render_png=png)
        identifiers = ("fake_owner_4", IDS[0], IDS[1], "fake_owner_5", IDS[2], "fake_owner_6")
        original = db.read
        prior = len(db.commits)

        def read(tx):
            values = tuple(witness(db, tx, key) for key in identifiers)
            return migration.read_legacy_asset_batch(db, tx, values, approved_scope=IDS), []

        with patch.object(db, "read", wraps=original) as reads:
            with self.assertLogs("gunicorn.error", level="WARNING") as output:
                with self.assertRaises(Unavailable):
                    db.transact(read, read_only=True)
            self.assertEqual([3, 3], [len(call.args) - 1 for call in reads.call_args_list])
        self.assertEqual([
            "WARNING:gunicorn.error:regular-legacy-migration-scope phase=outside-approved-batch",
            "WARNING:gunicorn.error:regular-legacy-sidecar-classification witnessed=6 missing=3 outside-approved=3",
            "WARNING:gunicorn.error:regular-legacy-sidecar-proof phase=sidecar-missing",
        ], output.output)
        self.assertEqual(prior, len(db.commits))

    def test_complete_sidecars_share_one_batch_and_fall_back_to_singles_only_on_explicit_size_cap(self):
        db = FakeDB()
        migration.persist_reviewed_legacy_regular_batch(db, IDS, read_witness=witness, render_png=png)
        original = db.read
        calls = []

        def batch_read(tx, *paths, require_complete):
            calls.append((tx, len(paths), require_complete))
            return original(tx, *paths, require_complete=require_complete)

        def read(tx):
            return migration.read_legacy_asset_batch(db, tx, tuple(witness(db, tx, key) for key in IDS)), []

        with patch.object(db, "read", side_effect=batch_read):
            result = db.transact(read, read_only=True)
        self.assertEqual([("read", 3, True)], calls)
        self.assertEqual([DATED.replace("Z", ".000000000Z"), None, None],
                         [entry["descriptor"]["publishedAt"] for entry in result])
        calls.clear()

        def too_large(tx, *paths, require_complete):
            if len(paths) > 1:
                calls.append((tx, len(paths), require_complete))
                raise FirestoreError("READ_CAP")
            return batch_read(tx, *paths, require_complete=require_complete)

        with patch.object(db, "read", side_effect=too_large):
            self.assertEqual(result, db.transact(read, read_only=True))
        self.assertEqual([("read", 3, True), ("read", 1, True), ("read", 1, True), ("read", 1, True)], calls)
        with patch.object(db, "read", side_effect=TimeoutError("socket unavailable")) as transport:
            with self.assertRaises(TimeoutError):
                db.transact(read, read_only=True)
            transport.assert_called_once()
