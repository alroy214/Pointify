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

## Draft exact GET and the 10-read budget

The private `communityGalleryExpertAssetBindings/{opaqueId}` must carry strict
schema 1, verified owner UID and Auth creation generation, canonical ID,
original publication time, three exact marker-presence booleans, and the
literal Boolean `guestAssetReadEnabled: true`. Missing, false, or strings are
denied. This is not emitted by any existing writer. All client reads and
writes against private bindings, plus asset list and writes, are denied.

The new GET checks bounds before other document lookups. At most one private
binding, one canonical row, one Auth generation, two erasure operations, two
owner fences, and three marker documents are accessed. The path helpers must
be the exact pure existing rules functions; each marker branch reads or checks
existence, never both. No global configuration/metadata/index document is read
on this exact route. A later composed Rules emulator run must exercise the
allowed path and both spellings of each denial before any deployed use.

The asset's canonical ID, MIME, PNG bytes, digest and hotspot must all match
the currently visible canonical row and its private originally approved
source; no canonical read exposure is introduced. #356’s independent
packaged app gate remains off pending the combined safe path. The main
GitHub picker is unchanged.

The bounded protected writer must validate the existing global public
configuration, prepare exact bindings and asset rows atomically, and remove
or turn off all retired bindings in that transaction. Owner/account
hide/erasure denies immediately from current source checks, even before
reconciliation. Since the exact GET does not read a global switch, a global
pause *must* atomically disable the bounded active bindings before it is
reported complete. It cannot be an independent switch flip with a later
cleanup. A proven restricted writer and coordinated pause/rollback are
required; neither is wired here. No runtime flags, cloud publication, or
Firebase deployment.

## Fixture-only operator preflight

The repository's existing `scripts/materialize_firebase_gallery.py` operator
entrypoint now accepts `--expert-fixture <reviewed synthetic receipt JSON>`
for **read-only Preview preflight**, not for deployment. Use only an existing,
separately approved keyless project-scoped Preview operator ADC session from
the deployment environment. The Gallery Actions identity is read-only and
must not be repurposed, granted a new role, or treated as a writer. This patch
registers no credential, role or writer. Proof of the operator's existing
restricted access and the actual fixture permit remains an out-of-band review;
the fixture JSON is not an authorization token.

The reviewed JSON has exactly `schema: 1`, `approvedSynthetic: true`,
`opaqueId`, `ownerUid`, `publicationId`, `sha256`, and `generation`. It contains
one explicitly reviewed synthetic fixture, not a wildcard, list, production
record, credential or public file. Do not save it in Git. The entrypoint checks
the exact non-emulator Preview project; `--apply` for a fixture is rejected
before ADC, even when the old metadata writer opt-in is configured. Ordinary
metadata materializer behavior and global settings are unchanged.

An attested same-transaction lookup checks the actual independent generation,
both erasure operations and fences, the three owner markers, global public
policy, the existing protected metadata binding and its same calculated opaque
ID, and the current canonical publication/digest/original verified PNG. An
eligible transition pairs the asset and exact private generation binding;
a disallowed known state retires both only if previously attached to this
fixture. The transaction plan has version/existence preconditions, creates no
duplicate on unchanged input, and emits only aggregate fixture status.
Unexpected observations abort without modifying the previous state; no
eligible fallback or cached replacement is inferred. The write branch rejects
the real Firestore adapter and is exercised only with an isolated in-memory
fixture database here. A future real apply requires independently verified
existing least-scope operator access, explicit permission for the exact
synthetic receipt, composed Rules proof and rollback discipline. No live
project was accessed to test this command.
