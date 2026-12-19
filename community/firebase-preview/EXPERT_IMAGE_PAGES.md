# Preview Expert Images pages (#371)

This is a separate Expert PNG inventory, not the mixed README latest-three
gallery. The app reads only exact Firestore documents. No collection list,
canonical document read, owner UID, or asset bytes are granted by this planner.

* Start at `communityGalleryImagePages/latest`; follow only its exact
  `next` document in the same collection, if non-null. The planner emits
  lowercase 64-hex page IDs; the client also accepts reserved 32-hex opaque
  IDs. Each page contains exactly `schema:1`, `ids` (distinct existing scoped
  Expert asset IDs, at most 25), and `next` (string or Firestore null).
  The next pointer is returned only with a verified real following eligible
  item and a full current page. Empty is an explicit current empty page.
* The app fetches approved PNGs using the existing exact
  `communityGalleryExpertAssets/{id}` Rules; the paging response is not an
  authorization to read media. Hidden or revoked assets fail individual
  lookup, including from a cached page ID. Both client gates remain off until
  the exact collection/path and operator are reviewed.
* Derive newest-first ordering from actual authoritative publication time
  (Firestore creation time only after the already established trusted
  attribution fallback) and a deterministic opaque ID tiebreaker.
* The planner's `complete` and `ready_ids` are attestations from a future
  trusted operator. A single Firestore read transaction must prove source
  completeness and exact owner/generation/visibility/job/review and verified
  current payload and asset binding. Do not feed prior projection metadata,
  fixture receipts alone, or the legacy 24-entry mixed gallery into it.
  The review cap is 250 candidates. Exceeding the bound, an unavailable
  asset, unknown source states, or incomplete input returns no update. This
  deliberately does not ship an unlimited inventory.
* Publish only after atomic versioned reconciliation is available: stage
  the exact bindings with authorization and replace `latest` together with
  all new pages, with a version check and bounded retirement of prior owned
  page IDs. Keep prior valid output on failed preflight. Avoid overwriting a
  live cursor's content or broadening private collection access. Do not
  turn on client gates before validating composed preview-only exact GET
  Rules and live-visibility behavior.

The stable app, all production projects, Animations, README gallery, and
live settings are unaffected. There is no writer or Rules deployment here.

## Reconciliation operator

`materialize_firebase_gallery.py --project pointify-community-preview
--reconcile-expert-images` is the default read-only candidate plan.
It scans canonical published Expert static PNGs without excluding old rows
by date, rechecks current authoritative owner/job/review, generation,
both erasure records and all visibility markers, and uses the exact existing
PNG/digest. If an otherwise eligible legacy source lacks an explicit
publication timestamp, the plan fails closed; it never mass-edits canonical
records. Preview's scoped, previously approved legacy repair remains separate.

Apply requires both an independently authorized existing ADC execution identity
with exact write permissions and explicit
`POINTIFY_PREVIEW_EXPERT_IMAGE_INVENTORY_WRITE=1` and server-side
`config/communityGallery.expertImageInventoryWriterEnabled == true`.
This change does not set either, grant IAM, or add an automation schedule.
The existing read-only GitHub gallery workflow cannot be reused to write.

The projection transaction updates both the dedicated page family and the
capped 1020 candidate index. Existing Vector metadata is preserved and only
used for ordering the legacy mixed index. Exact pairs and prior page/item
retirement are version-conditional and limited to records recorded in the
private operator ledger. An older unadopted fixture is never cleared by a
new generic operator; canonical Rules continue to revoke it immediately.
Unknown, malformed, over-limit or incomplete input prevents ALL writes.
Internal limits are 250 candidate rows, 6 MB original PNG data and 200
conditional writes. The existing Firestore authorization Rules remain the
authority for each guest asset; this does not grant list/read access.

This callable is deliberately independent of the hosted publication
gateway: Android owner hide/restore and account erasure mutate Firestore
independently. Remaining activation requires a reviewed existing authorized
runner to invoke it on applicable canonical changes (or approved periodic
catch-up), plus exact Preview rules for paged metadata. Do not state that
these are live until the actual operation and compatible client are verified.
