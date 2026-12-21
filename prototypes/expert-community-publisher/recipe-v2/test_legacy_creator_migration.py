"""Creator migration uses exact authoritative public and private legacy bindings."""
import unittest

from creator_portfolio_enrollment import CreatorEnrollmentUnavailable, enroll_existing_public_creator, resolve_creator_enrollment
from firestore_server import native_erasure_operation_path
from test_creator_portfolio_enrollment import ALIAS, GENERATION, ORIGIN, TX, UID, State


class LegacyFixture(State):
    def __init__(self):
        super().__init__()
        self.rows[("config", "community")]["publicCreatorSplitEnabled"] = True
        item = "9" * 32
        marker = {"schema": 1, "uid": UID, "generation": GENERATION, "vectorMarker": False, "ownerMarker": False}
        self.rows[("publicCreatorIndexBindings", ALIAS)] = marker | {"items": [item]}
        self.rows[("publicCreatorProfiles", ALIAS)] = {"alias": ALIAS, "name": "@lunar_otter_1234", "items": [item]}
        self.rows[("publicCreatorIndexBindings", ALIAS, "items", item)] = marker | {"slot": "1", "publishedAt": ORIGIN}
        self.rows[("publicCreatorProfiles", ALIAS, "items", item)] = {"id": item, "title": "Pointer 1"}
        self.rows[("designs", UID + "_1")] = {
            "ownerUid": UID, "slot": "1", "status": "published", "version": 1, "hasImage": False,
            "publishedAt": ORIGIN, "title": "Pointer 1",
        }
        self.commits = []

    def transact(self, callback, *, read_only=False):
        outcome, writes = callback(TX)
        if writes:
            assert not read_only
            self.commits.append(writes)
            self.apply(writes)
        return outcome


class CreatorMigrationTest(unittest.TestCase):
    def test_migrate_authoritative_alias_once_and_keep_same_public_link(self):
        db = LegacyFixture()
        self.assertEqual("linked", enroll_existing_public_creator(db, ALIAS))
        scope = resolve_creator_enrollment(db, TX, ALIAS)
        self.assertEqual((ALIAS, UID, GENERATION, "@lunar_otter_1234"),
                         (scope.alias, scope.uid, scope.generation, scope.public_name))
        self.assertEqual("existing", enroll_existing_public_creator(db, ALIAS))
        self.assertEqual(1, len(db.commits))

    def test_existing_canonical_alias_preserved_and_old_alias_remains_readable(self):
        db = LegacyFixture()
        canonical, writes = db.enroll(alias="c" * 32)
        db.apply(writes)
        self.assertEqual("existing", enroll_existing_public_creator(db, ALIAS))
        self.assertEqual(ALIAS, resolve_creator_enrollment(db, TX, ALIAS).alias)
        self.assertEqual(canonical, resolve_creator_enrollment(db, TX, canonical.alias))
        self.assertEqual([], db.commits)

    def test_public_handle_alone_is_never_authority(self):
        db = LegacyFixture()
        del db.rows[("publicCreatorIndexBindings", ALIAS)]
        with self.assertRaises(CreatorEnrollmentUnavailable):
            enroll_existing_public_creator(db, ALIAS)
        self.assertEqual([], db.commits)

    def test_hidden_recycled_and_erased_bindings_are_not_migrated(self):
        changes = [
            (("designs", UID + "_1"), "status", "hidden"),
            (("publicCreatorIndexBindings", ALIAS), "generation", GENERATION - 1),
            (native_erasure_operation_path(UID), "phase", "pending"),
        ]
        for path, key, value in changes:
            with self.subTest(key=key):
                db = LegacyFixture()
                db.rows.setdefault(path, {})[key] = value
                with self.assertRaises(CreatorEnrollmentUnavailable):
                    enroll_existing_public_creator(db, ALIAS)
                self.assertEqual([], db.commits)
