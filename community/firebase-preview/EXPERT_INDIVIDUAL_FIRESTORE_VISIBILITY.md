# Pointify Preview: Firestore-only Expert visibility (#315)

The Android adapter reads one canonical `expertV2PublicMedia/{publicationId}`
document from Firebase's server and writes only the existing
`publicationVisibility` marker. It checks a receipt derived from the current
owner and immutable job, checks the server's canonical digest, and requires
a server round trip after the state change. The renderer is not a visibility,
catalog, identity, or acknowledgement dependency for this adapter.

The Rules fragment is additive only for a verified current owner and an exact
existing trusted V2 publication. It relies on the live common authorization
and erasure helpers and has no anonymous/list/create/delete grants. Its only
owner update is `visible` ↔ `hidden`; canonical bytes, status, owner, timestamps,
publication counters and shared feed are all unchanged. Keep the flag off
until the actual live Rules source and all existing read grants are reviewed.

The UI is intentionally not mounted by this slice. A dedicated next step must
bind the Studio status surface to this adapter, without falling back to any
renderer route. Review direct public reads, ratings and the app public
catalog, including existing grants that are ORed in Rules. Gallery staging
already filters the canonical marker. Existing GitHub release files retire
after the trusted README update and asset cleanup, not at transaction time.

Before rollout, validate owner/other/guest get and update, unchanged sibling
and original digest, same-ID republish, erasure guard, disabled or malformed
marker, and no allowance for media bytes or author/count changes in emulator
rules against the exact approved export. No hosting or deployment included.
