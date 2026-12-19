# Preview exact Expert PNG asset projection (#315)

Draft only. The unmounted reader accepts one opaque index ID, reads only
`communityGalleryExpertAssets/{id}` anonymously from the verified Preview
Firestore REST origin, and has no alternate path. List, canonical-media GET,
auth tokens, redirects and externally cached links do not exist in this
reader. A denied, malformed, or unavailable response is not content. The
projected PNG is bounded, digest checked, and returned with the existing
canonical V2 public ID for favorite/rating compatibility. The original PNG
is not reconstructed. This slice does not support GIF.

The candidate constructor reuses the protected projector's exact current
private binding and transaction: account visibility, original publication
time, current canonical owner, current individual marker, and verified media
bytes are required. Legacy rows without a proven explicit publication time
stay unprojected here. The helper returns data in memory; neither it nor a
workflow writes anything. Existing Preview materialization stays unchanged.

**Required before any real use:** a reviewed restricted writer must overlay
asset creation/refresh and retired asset deletion on the existing verified
projector transaction, with the same opaque bindings and a bounded verified
selection. No general IAM, public writer, inline images in Git or new billed
service. The anonymous rules must recheck current canonical visibility and
the bound digest/bytes from the live source at every exact GET; also require
the current account/generation and both legacy/current operation and fence
spellings. Never expose the private binding or grant canonical list or GET.
Do not declare existing downloaded copies or GitHub HTTP cache revoked.

The existing #350 metadata rules do not authorize assets. A naïve asset rule
uses 11 document access calls for global config, binding, canonical source,
three visibility markers, generation and both erasure operation/fence forms
(before a second gallery configuration). That exceeds the per-read budget;
do not omit checks to fit. A separately reviewed Rules layout under the real
budget and a scoped existing writer are required. The new path remains denied.
Keep #356 activation off until that design and exact guest/owner/other-account
Preview acceptance pass. No runtime configuration or deployment here.
