# Lease-bound Expert V2 dry plan

This source leaf uses #167 evidence and the real #159 store's
`assert_current_in_transaction` hook. It runs only on loopback
`demo-pointify-erasure` with the bound demo store and accepts only a current
Expert phase lease with no partial cursor. Reconciliation and version reads
are in the same read-only transaction as the lease checks. It compares the
server-pinned original identity generation supplied by a trusted caller,
not a request-body field, and checks lease validity again after reconciliation.
Real Firebase Auth generation/revocation checks are not implemented here.

The result contains only aggregate counts and a digest for this lease's exact
versions. Refresh the digest if any candidate or shared feed version changes;
an expired or reacquired lease cannot use the previous digest. This dry plan
does not expose paths, identities, other owners' content, an executable delete
list or a mutation interface. Unknown legacy ownership, unexpected scope,
more than 25 rows in any bounded collection, an invalid feed or unreconciled
counts block the plan. Evidence must be obtained before deleting any jobs or
reviews needed to attribute public media.

A future mutation would have to reacquire complete evidence under the same
write transaction, enforce per-document versions, take only proved owner V2
rows, preserve the ordering and values of all other feed entries, and remove
the reconciled owner-only counter with the owner media. Separate phased deletes
cannot destroy the very receipts used to attribute remaining public content.
No proof here covers slots, quotas, V1, curated paths, live write fences,
cleanup checkpoints, historical unknown schema, or real account erasure.

For local tests use both #167 and the #159 branch at `905ba065668c89ce155f100d1f6bdef84d90b2c0`
(including #154 and the generation identity module). Put #159's recipe-v2
directory and this library's package parent on `PYTHONPATH`. Run Firestore
emulator 1.19.8 with `--host 127.0.0.1 --port 8948 --project_id demo-pointify-erasure --single_project_mode true`,
then `FIRESTORE_EMULATOR_HOST=127.0.0.1:8948 python -m unittest -v test_expert_erasure_plan_emulator`.
Three unskipped real store/inventory tests cover exact ownership/neighbor
preservation, generation mismatch, stale changed feed, lease expiry and
renewal, wrong phase, and blocking on missing legacy attribution. Only test
fixture setup writes, solely to the disposable demo project.
