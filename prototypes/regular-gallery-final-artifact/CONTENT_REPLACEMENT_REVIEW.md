# Preview Regular replacement (review only)

The callable defaults to dry-run. The existing pinned Preview-only Render owner
route is available only behind explicit POINTIFY_PREVIEW_REGULAR_REPLACEMENT
activation with the already authorized gallery sender. The app probes actual
server support and a validated revision before enabling Update. An eventual authorized Preview owner endpoint must supply the exact
last confirmed Firestore source version, current slot incarnation and unique
explicit request ID; never allocate a replacement slot.

Before rendering, verify the full existing publication and stable-ID authority,
same generation and all current visibility/erasure gates. Render new PNG
outside the transaction, then repeat the exact verified snapshot. A conditional
same-slot transaction changes only pointer and updatedAt; the stable ID, slot,
owner and publication time never move. It commits an immutable exact PNG/profile
receipt, the replacement current head, stable freshness revision and delivery
invalidation together. Existing published artwork stays accepted until this
transaction succeeds. No fallback to old artwork is permitted when the new head
is malformed.

The stable catalog reader independently verifies original and current media.
Hidden, deleted and erasing sources do not accept replacement writes or emit
current artwork. Exact replay is read-only. A stale queue consumer cannot
overwrite the post-commit current delivery revision. A future authorized worker
can enqueue the exact committed source version through
`prepare_replacement_delivery`; only its observed committed version is trusted.

Remaining: review/activate the existing Preview-only mount and paired app,
then verify live gallery delivery and tablet E2E. An accepted wake is not proof
the GitHub gallery updated. The editor refreshes authenticated server state on
entry/resume/context changes or explicit refresh; there is no streaming listener.
Existing Firestore Rules and public data are untouched.
