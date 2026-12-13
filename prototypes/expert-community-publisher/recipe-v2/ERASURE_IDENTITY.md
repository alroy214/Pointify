# Destructive account operations: Preview authentication boundary

`preview_erasure_verifier()` binds a separately configured Firebase Admin app to
`pointify-community-preview`, accepts only the raw ID-token string from a
trusted ingress, and returns an internal identity plus its Auth account
creation time. It does not initialize credentials, mount any route, or touch
accounts or the existing Expert/Community/login flows.

- Require a valid, project-bound signed Firebase **ID token**, verified by the
  Admin SDK with revocation/disabled checks and zero clock skew. The Auth
  emulator configuration, alternate project, and tenant or anonymous/custom
  sign-in are rejected by this future deletion-only path.
- Require verified email both in the signed token and in the matching, current
  enabled Auth record. Password or Google correspond to the current app's
  sign-in methods. The token's signed `auth_time` must be at most 300 seconds
  old; issuing or refreshing a token alone is not reauthentication.
- In addition to the SDK check, compare the current user's revocation cutoff to
  signed `auth_time`. The Python SDK currently [compares its revocation
  cutoff to token issue time](https://github.com/firebase/firebase-admin-python/blob/main/firebase_admin/_auth_client.py).
  The stricter check fails closed when the authenticated session predates that
  account cutoff, or the current account was created after that authentication.
- The actor contains no token, credentials, or email address. Read the
  original Auth creation timestamp as private metadata to pin the durable job
  to an account generation; do not expose that timestamp in HTTP or logs.
  The state machine's explicit destructive confirmation and final fresh-time
  check remain mandatory.

Sources: [Firebase token claims](https://firebase.google.com/docs/auth/admin/verify-id-tokens),
[Admin Python verifier](https://firebase.google.com/docs/reference/admin/python/firebase_admin.auth#verify_id_token),
[session revocation](https://firebase.google.com/docs/auth/admin/manage-sessions).

Run `python -m unittest -v test_erasure_identity test_account_erasure` from
this directory. Identity tests substitute a fake Admin API; they verify the
adapter arguments and fail-closed policy, not Google signing certificates,
a deployed identity or the required live credentials.

**Activation remains blocked.** Verify a dedicated Preview Admin app and
least-privilege Auth access, and keep this off normal publication paths. Bind
the original creation timestamp in the same fenced operation start transaction
and recheck it before any destructive trusted worker action, especially the
final Auth deletion. A boolean, UID or timestamp in HTTP input cannot grant
access. The future endpoint still needs an explicit confirmation, an exact
Preview Firebase/Firestore adapter, and signed-test-account proof through
password and Google reauthentication, with no billing or Production changes.
