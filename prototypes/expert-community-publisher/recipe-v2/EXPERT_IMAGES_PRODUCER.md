# Review-only Preview Expert Images producer

`add_verified_expert_png` defaults to dry-run. It expects canonical publication ID
and reviewed digest from an authorized existing queue event, and independently
re-reads the exact canonical source, verifies the original PNG bytes and owner
job/private review, and checks current account generation, current visibility
and lower/upper-case erasure operations/fences in the same transaction.

It reads and validates the complete current enabled image page/receipt chain.
Successful updates create the original asset and private binding, add the opaque
ID computed by the existing publishedAt-based projection, and atomically move
all page receipts and the configuration revision forward. No unrelated settings
are modified. A matching replay is a no-op; an existing partial asset, out-of-order
publication, malformed/over-cap pagination, or any missing proof fails closed.
Previously supported entries remain in place; no historical assets or attribution
are rewritten. A 10-page operational ceiling intentionally fails closed rather
than producing a truncated index; raise it only with a tested workload bound.

The callable is intentionally not registered with the queue worker or exposed as
an HTTP route until the exact live event owner, release baseline, and repeatable
guest checks are verified. This initial bounded slice handles new Expert PNG
publication only; hiding/deletion continue to be blocked at read time by Rules
and are not claimed to rebuild stored page membership. Do not release a client
requiring this draft by itself.
