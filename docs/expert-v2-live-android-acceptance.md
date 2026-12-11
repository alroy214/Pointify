# Expert V2 live Android Preview acceptance

The manual workflow runs the regular checks on its exact commit, then builds a matching Preview debug APK/instrumentation pair. It does
not sign, upload, or release an APK. The app uses the scoped Preview Firebase
project and the fixed Render HTTPS ingress with ordinary platform TLS.

The job environment `pointify-expert-v2-live-preview` must be limited to the
protected rehearsal branch with approval. Set the client-only
`POINTIFY_PREVIEW_FIREBASE_CLIENT_CONFIG` variable, synthetic verified account
UID as `POINTIFY_LIVE_ACCEPTANCE_UID`, the expected assertion as
`POINTIFY_LIVE_EXPECTED_ROUTE` (`primary`, `backup`, or `failover`),
a previously verified synthetic job ID for read-only verifier preflight as
`POINTIFY_LIVE_PROOF_CANARY_JOB`, and a single environment secret
`POINTIFY_LIVE_PREVIEW_ACCOUNT` containing exactly JSON email and password for
that existing synthetic Preview account. Never use a personal account or an
admin key. The secret is passed over stdin to the private files directory of
the disposable debug APK, read and deleted before sign-in, and excluded from
both APKs, command arguments, general logcat, evidence, and artifacts. The
runner clears app state even if the test fails. Public output reports which
asserted route passed without printing the private job, account, or asset IDs.
GitHub requires a standalone manual workflow to already exist on the default
branch before dispatch. Without touching default or #95, the existing registered
`checks.yml` workflow can instead call this as a reusable job only when
manually dispatched on the rehearsal branch, after its existing checks and
emulator matrix. Do not apply both launcher variants.

Each invocation consumes one private slot and, if confirmation succeeds, one
Preview publication and the existing server-side quota. The operator should
check that the synthetic account has capacity and that Preview publishing is
approved before dispatch. The test will fail rather than clean up or remove a
real server record. It submits a fresh numeric GIF recipe in the ordinary
Firebase SDK owner transaction, uses the Android client's dispatch and review
requests, checks its fresh job is not published, calls explicit confirmation,
then checks the guest catalog and exact bytes against the reviewed GIF.
It does not treat a healthy ingress or one successful publication as routing proof.

## Evidence for provider-specific acceptance

Use the same APK pair and fresh jobs for each gated exercise. Do not accept an
Android argument or a public endpoint to choose a provider or inject a failure.

- Primary: record a fresh job for which the trusted job record assigns
  provider `primary`, generation 1, and the reviewed render digest; correlate
  with the actual successful Vercel render.
- Backup: exercise existing server-controlled Preview backup routing. Correlate
  the job and digest with an actual Render worker render. Generation 1 can
  prove direct backup but does not prove that a primary request failed.
- Failover: correlate a typed, server-observed primary failure or lease expiry
  for the same job with its fenced transition to generation 2 and successful
  Render output. Use an independently scoped, server-operator-only Preview
  control if a fault needs to be arranged. A dry-run, client toggle, or direct
  backup-only scenario must be labelled separately.

The staged verifier calls the fixed ingress over ordinary HTTPS and signs in
using the same synthetic account, solely to retrieve a server-owned receipt:
`GET /api/expert/v2/jobs/{jobId}/acceptance-receipt`. It sends no render or
fault parameters. The Preview-only route must authenticate a verified pilot
owner, verify job ownership, and respond with exactly `jobId`, `provider`
(`primary`/`backup`), `renderer` (`vercel`/`render`), `generation`,
`reviewSha256`, and `priorPrimaryOutcome` (null, or a real trusted
`provider_timeout`, `provider_unavailable`, or `lease_expired`). Do not
emit a prior outcome inferred only from user input or an uncorrelated outage.

The read-only receipt route is a deployment prerequisite, not a feature
enabled by this workflow. Before allowing the Android test to create a job,
the workflow requires a valid existing receipt from the same synthetic owner.
Without the route/canary, or if the post-publication provider receipt does not
prove the assertion and match the Android job/digest, acceptance fails.
An independently scoped, trusted CI read of existing Firestore job records
is a compatible substitute only if it enforces the same checks and keeps IDs
private. The scoped environment variable chooses the assertion, not routing.
