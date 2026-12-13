# Revocation-aware Firebase identity for native Preview visibility

The optional #200 worker accepts a separately initialized, explicitly named
Firebase Admin SDK app (`pointify-preview-native-visibility`) for exactly
`pointify-community-preview`. Set a finite Admin app `httpTimeout` (1–8 seconds)
when composing the approved live worker. No app is initialized, no credentials
are loaded by this helper, and no anonymous/local/default-app or emulator
fallback is used. The shared existing `http_gateway.firebase_verifier` invokes
the official `verify_id_token(..., check_revoked=True)` path on every check.
The wrapper also requires exact issuer/audience, verified email, same UID/sub,
time claims, and ordinary non-tenant project identity. It only returns the
claims required by #188; failures never disclose provider exception details.

[Firebase session guidance](https://firebase.google.com/docs/auth/admin/manage-sessions)
describes the online revocation check. The SDK consults the user's current
account metadata, using the read-only [accounts lookup API](https://docs.cloud.google.com/identity-platform/docs/reference/rest/v1/projects.accounts/lookup).
The permission to verify for the already-approved dedicated Preview service
principal is `firebaseauth.users.get` (see [IAM permissions](https://docs.cloud.google.com/iam/docs/roles-permissions/firebaseauth));
an access token needs the appropriate Identity Toolkit or Cloud Platform scope.
Firestore's existing Datastore access token alone is not an Auth lookup token.
No Auth write, token signing, keys, project-wide admin, or arbitrary user listing
is needed. Do not grant a broader role simply to make the gate pass.

Before activation separately verify, with an approved disposable Preview test
account, that the existing principal has only the required read permission and
that ordinary verified Firebase ID-token verification and current-account lookup
actually succeed on the intended host. Verify revoked/disabled handling in a
disposable explicitly approved fixture, never by revoking real users; prove no
acceptance on lookup failure. Current Python bundles do not package or initialize
the SDK for this worker. Do not swap in ordinary offline JWT verification.
No live credentials or SDK network access are used by the unit tests.
