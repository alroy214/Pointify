# Reversible account visibility: blocked transport contract

This is an isolated cross-component test, not a new server mount or app
capability. It integrates exact #155 vector/account marker writes and #152's
existing Expert guest and catalog read paths on a disposable emulator. It does
not modify a live project, #95, #164, credentials, IAM, data, or deployment.

## Confirmed source behavior

- #164's `CommunityAccountPrivacyGateway` is deliberately optional. It takes
  reviewed `CommunityVisibilityReview(hidden, revision: String)`; verifier
  wiring and an HTTP client are absent, and the UI has no caller-selected UID.
  It must continue to stay unavailable until the whole provider is ready.
- #155 updates only the trusted caller's vector/profile and normalized Expert
  owner markers in one compare-and-set transaction. Its revision is a
  nonnegative integer. When a future gateway is approved, agree on one
  canonical revision serialization (e.g. decimal string with a defined upper
  bound) before writing HTTP parsing. Use the committed response as authority.
- #152 looks up attributed Expert owner markers at read time. In compatibility
  mode a legacy row without owner attribution can remain public and cannot
  be hidden by UID. Exact owner migration/audit and explicit enforcement of
  `requireAttributedPublicMedia` remain mandatory before claiming a full hide.
- Exact #95's named Firebase app/package/project binding is a client runtime
  check, not app attestation verified by a server. The mounted Expert
  `project_token` verifies the Firebase project and user ID/email claims,
  not which APK called it. #92's `community/FIREBASE_SETUP.md` explicitly
  leaves Play Integrity/App Check off and supports stock and modified devices.
  The source audit found no configured server-verified replacement.
  Do not substitute an app package header, API key, user input, body UID,
  or a client self-assertion; do not quietly add Play Integrity or App Check.
- Keep a reversible visibility endpoint unmounted until the verified
  application trust requirement is specified without widening device policy,
  active vector rules and legacy paths are reconciled, Expert attribution is
  enforced, and the Android adapter pins the verified account across waiting
  and sign-out. No backup or Auth mutation belongs in these operations.

## Reproduction

Use a locally isolated Firestore emulator 1.19.8 with
`--host 127.0.0.1 --port 8945 --project_id demo-pointify-visibility --single_project_mode true`.
From this directory run
`FIRESTORE_EMULATOR_HOST=127.0.0.1:8945 PYTHONPATH=.. python -m unittest -v test_account_visibility_contract_emulator`
with project Python fixture dependencies installed. The guest read paths are
invoked in-process on synthetic rows. No network to identity providers, new
WSGI route, actual production capability assertion, or user state is involved.
