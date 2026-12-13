# Unmounted Preview visibility request contract

This source-only slice does not register a route in Android, Vercel, Render,
nor any existing ingress. It only adapts #164's reviewed revision to #155's
real compare-and-set and includes isolated demo evidence. It makes no change
to deletion, reauthentication, Firebase Auth, backup, replica or Rules.

- Exact internal request contract: GET /v2/community/account/visibility
  returns `{"hidden":false,"revision":"0"}` for the current verified account
  once ready. POST at the same path accepts only `hidden` (boolean) and
  `expectedRevision` (canonical unsigned decimal string within signed 64-bit
  storage, no extra fields). It returns the committed state and decimal
  revision. Responses are not cacheable and never include user IDs, marker
  locations, app proofs or underlying details.
- No account ID is accepted in the URL/query/body. A trusted Firebase
  verifier derives UID and verifies the applicable signed token and current
  session. The separate server-side app-policy verifier receives the original
  proof and verified principal. None of those verifiers is configured here.
  Missing providers or wrong project are unavailable; wrong credentials and
  app binding never reach the store. Unverified headers/package/API keys or
  user-provided identity cannot replace those verifiers.
- Both review and mutation require exact Preview project's attributed-media
  policy and a trusted attribution readiness callback using the same
  transaction as the marker/inventory reads. An unknown legacy vector,
  contradictory visible data, missing/mismatched revision/marker, or unknown
  Expert attribution stops the operation. The callback is not a dummy
  Boolean flag: in a real deployment it must bind current audit evidence
  to both active read providers and their enforced schemas.
- #92's stock/modified Android parity and no-app-attestation decision stays
  unchanged. The fixture verifier's proof/header is simply an internal
  contract example, not an approved real app-attestation mechanism and not a
  change to Firebase App Check or Play Integrity. Reconcile actual active
  Rules with #155 and complete #166 ownership reconciliation first. Do not
  mount this until the app-trust decision, actual deployment providers and
  Android adapter have been approved and verified together.

## Disposable replay

Start Firestore emulator 1.19.8 with
`--host 127.0.0.1 --port 8947 --project_id demo-pointify-visibility --single_project_mode true`.
From this directory run:
`FIRESTORE_EMULATOR_HOST=127.0.0.1:8947 PYTHONPATH=.. python -m unittest -v test_account_visibility_transport_emulator test_account_visibility_contract_emulator test_vector_account_visibility`.

The fixture invokes the callable in process, never mounts an HTTP listener,
and simulates verifiers explicitly. Real Firestore transactions change only
synthetic vector and marker records. This is not proof of live providers or
creds, and no real data, deployment, production settings or #95 are touched.
