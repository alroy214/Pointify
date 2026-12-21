from hashlib import sha256
import unittest

from compose_preview_named_cursor_rules import ABSENCE, AUTH_ANCHOR, compose


GUARDS = "\n".join(f"    function {name}(uid) {{\n      return false;\n    }}" for name in (
    "nativeErasureOrdinaryReadAllowed", "nativeErasureOrdinaryWriteAllowed",
    "nativeErasureFenceMatches", "nativeErasureGenerationPath", "privateBackupOwner", "nativeAppDeletionPending",
))

FIXTURE = f"""rules_version = '2';
service cloud.firestore {{
  match /databases/{{database}}/documents {{
{GUARDS}
    function nativeAuthReservationValid(key, data) {{
      return true
{AUTH_ANCHOR};
    }}
    match /pointifyPrivateBackups/{{uid}}/snapshots/current {{
      allow get, delete: if privateBackupOwner(uid);
      allow update: if nativeErasureOrdinaryWriteAllowed(uid);
    }}
    match /pointifyPrivateBackups/{{uid}} {{
      allow get, delete: if nativeAppDeletionPending(uid);
      match /snapshots/{{snapshot}} {{
        allow get: if nativeAppDeletionPending(uid);
        allow list: if nativeAppDeletionPending(uid) && page(100);
        allow delete: if nativeAppDeletionPending(uid) && snapshot == 'current';
      }}
    }}
    match /{{document=**}} {{
      allow read, write: if false;
    }}
  }}
}}
"""


class ComposeNamedCursorRulesTest(unittest.TestCase):
    def compile(self, source):
        data = source.encode()
        return compose(data, sha256(data).hexdigest()).decode()

    def test_replaces_existing_legacy_grant_and_adds_independent_reservation_guard(self):
        candidate = self.compile(FIXTURE)
        self.assertNotIn("allow get, delete: if privateBackupOwner", candidate)
        self.assertIn("allow get: if privateBackupOwner(uid) && namedPrivateLegacyProofAllowed(uid);", candidate)
        self.assertIn("allow delete: if privateBackupOwner(uid);", candidate)
        self.assertIn(ABSENCE, candidate)
        self.assertEqual(3, candidate.count("match /pointifyPrivateBackups/"))
        self.assertIn("allow get: if snapshot != 'named' && nativeAppDeletionPending(uid);", candidate)
        self.assertIn(
            "allow get: if canReadNamedPrivateBank(uid) || namedPrivateCleanup(uid) || namedPrivatePreparing(uid);",
            candidate,
        )
        self.assertIn("!exists(namedPrivateBackupPath(uid)) || namedPrivatePreparing(uid)", candidate)
        self.assertIn("allow list: if false;", candidate)

    def test_fails_closed_on_digest_mismatch_duplicate_scope_or_double_install(self):
        with self.assertRaisesRegex(ValueError, "digest mismatch"):
            compose(FIXTURE.encode(), "0" * 64)
        duplicate = FIXTURE.replace(
            "    match /{document=**}",
            "    match /pointifyPrivateBackups/{uid}/{leaf=**} {\n    }\n    match /{document=**}",
        )
        with self.assertRaisesRegex(ValueError, "Unexpected private backup"):
            self.compile(duplicate)
        with self.assertRaisesRegex(ValueError, "helper already present"):
            self.compile(self.compile(FIXTURE))


if __name__ == "__main__":
    unittest.main()
