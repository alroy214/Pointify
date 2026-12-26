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

The post-commit hook is wired only on the existing Render Preview backup queue.
It is not exposed as an HTTP route. With the existing Preview project,
trusted event sender and creator enrollment configured, an explicit operator
mode `POINTIFY_PREVIEW_EXPERT_IMAGE_PAGES=review` executes the same preflight
without writes; only `apply` permits the exact transaction. Unset mode leaves
the deployed behavior unchanged. The hook runs after the exact owner/digest
commit and before the GitHub wake; a failed projection is retried by the same
idempotent confirmation, without duplicating the canonical publication.
Optional verified artwork credit is committed in the same image/page batch.

Hiding/erasure/withdrawal remain live visibility decisions at the existing
per-asset Rules guard. A page is only an opaque membership list: a missing,
hidden or erased asset (403/404) is dropped individually, with neighboring
cards still available and the next pointer unchanged. Restore of the same
eligible original can become visible on reload without re-uploading.
This slice does not claim physical pruning of retired opaque IDs from pages.
