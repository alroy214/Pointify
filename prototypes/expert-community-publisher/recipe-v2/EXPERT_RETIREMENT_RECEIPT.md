# Expert V2 retirement receipt conformance

Isolated demo only. The new collection/path and schema version **propose** a
future trusted receipt, not an existing deployed contract. No producer,
activation, write, operation/phase transition, or deletion is implemented.

Pre-retirement, the #173 dry plan now also binds the exact sorted published
job and private review versions to its lease-specific snapshot digest. The
three digests (versioned snapshot, ordered successor feed, and ancestry) must
be durably pinned by a future trusted preflight/checkpoint independently of
the receipt. Never pass client data as TrustedPreflight. Historical feed digest
identifies the preflight successor projection, not a freeze on legitimate
later publications by neighboring accounts.

Post-retirement, one read-only transaction on loopback demo checks the real
#159 Expert Public lease and original identity generation, exact receipt path
and operation, receipt schema version and bounded, ordered unique owner job
refs. It re-derives the public IDs and exact ancestry commitment, checks
unchanged original job/review versions, absent subject media and counter,
and no subject feed references. Missing receipts, changed sources, surprising
data and stale leases never count as retirement. Returns status only and can
re-check an unchanged receipt on a newly claimed current lease with the same
pinned generation. Uses projected schema fields; extension fields are not
a source of authority.

Fixture conformance is not evidence that atomic retirement occurred live or
that all candidate rows are known. A future atomic writer must produce this
receipt in the same guarded CAS transaction as its public projection updates,
prove all deployed writers are quiescent and hold the preflight binding
independently, and later handle receipts and attribution data under an
explicit retention/cleanup policy. Unknown legacy data never gains proof
by being absent. No Auth, routes, keys, deploys, live access, or app scope.

Run in the same local environment described for #172, using the exact #159
stack on PYTHONPATH, loopback `demo-pointify-erasure` and
`python -m unittest -v test_expert_retirement_receipt_emulator test_expert_erasure_plan_emulator`.
Only the test fixture synthesizes prior stored evidence.
