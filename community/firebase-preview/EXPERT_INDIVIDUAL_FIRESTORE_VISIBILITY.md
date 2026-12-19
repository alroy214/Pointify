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

Studio's exact owner status and action can opt in to this adapter via a strictly
boolean `enableFirestoreExpertVisibility` in packaged Preview configuration.
Normal Preview staging intentionally does not emit it. While absent or false,
existing status behavior is unchanged and there is no new write action. The
enabled path uses only Firestore; a missing or denied direct response stays
unavailable and never falls back. Review direct public reads, ratings and the
app public catalog, including existing grants that are ORed in Rules. Gallery staging
already filters the canonical marker. Existing GitHub release files retire
after the trusted README update and asset cleanup, not at transaction time.

Before rollout, validate owner/other/guest get and update, unchanged sibling
and original digest, same-ID republish, erasure guard, disabled or malformed
marker, and no allowance for media bytes or author/count changes in emulator
rules against the exact approved export. No hosting or deployment included.

One combined Preview acceptance, not extra test loops: use two published
synthetic Expert cursors, enable only after reviewed guest asset/read rules,
hide one in Studio, check anonymous gallery and same image/download path (other
cursor remains visible), reject a different user's write, then republish and
see the exact same ID and bytes. Confirm the subsequent scheduled gallery
refresh retires its old GitHub asset while hidden. Do not mark live from CI.
