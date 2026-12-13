# Explicit Spark visibility receipt policy (source only)

When eventually authorized, configure the approved worker with a single policy
for the same trusted Preview Firestore instance:
`SparkVisibilityProofPolicy(db, enabled=True, limits=approved_limits)`,
and pass `policy.admit` as the #201 `admit_proof` dependency. There is no default
limit, enable flag, fallback, quota reservation, or environment activation.
A trusted maintenance runner may call `policy.cleanup_expired()` separately
outside request handling once its exact marker/Rules, schedule and budget have
been approved. This source contains no scheduler and invokes no live data.

Admission counts both nonce and ticket mints conservatively, including aborted
client flows. Each successful mint atomically performs up to three document
writes (two counters and one receipt); a successful challenge consumes its
nonce in a separate write before provider verification. Final visibility
consumes the ticket atomically with the existing visibility writes. These are
app-proof quotas, not guarantees about the entire project's Firestore usage.
Firestore retries can repeat reads; explicit limits must leave headroom for
other Preview operations and measured Spark daily free quotas. Aligned windows
can admit up to two windows' allowances near a boundary. Existing owner quota
rows persist across windows; their retention is separate from receipt cleanup,
and the global cap bounds creation only per window, not all-time storage. Keep
the configured window length fixed while its quota rows exist.

Live and demo receipt namespaces are distinct: live code uses trusted
`nativePreviewVisibilityProofReceipts`, older disposable tests retain
`syntheticVisibilityAppProofs`. Confirm the new collection has no legacy live
records and that untrusted clients cannot read or write it or the quota
collection. Verify backend permissions and actual approved budgets instead of
setting storage readiness based on this code alone. Using the same integer
expiry as #188, cleanup queries only the dedicated collection in one
read-write transaction, conservatively after a separately approved grace period.
It validates namespace, ID, original exact schema, expiry, and update version
before each preconditioned deletion; refuses malformed records rather than
deleting them. Every pass commits at most its explicit bound (hard bounded
50; not a production recommendation), and never scans the previous synthetic
receipt namespace or deletes an active/in-flight valid proof.

No Firestore TTL feature, scheduler/service configuration, credentials, access
change, production, signing, or deployment. The actual Preview attributes and
storage readiness gates remain mandatory. Fixture uses only the disposable
Firestore demo project.
