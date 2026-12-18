# Direct Firebase gallery (Preview candidate)

Issue #260. This replaces the proposed Render delivery for the hourly gallery.
No new host, credentials in GitHub or public access to canonical media collections.

- The trusted writer must publish a bounded index of **opaque candidate IDs** in
  `communityGalleryCandidates/latest` and matching tiny metadata documents.
  Ownership and canonical paths live in private bindings.
- Every candidate from that index is then read as an anonymous Firestore guest.
  Its rules recheck the current canonical publication, its original timestamp,
  and account visibility. No private attributes or media bytes leave the reader.
- The hourly job is read-only in this revision. The public writer/index is not
  deployed, and no app link or browser file endpoint is supplied by this code.
  Do not publish a stale or incomplete list. Rendering and publishing only follow
  once working import URLs can honor the same exact check.
- No changes to the existing app catalog, Expert publisher, release feed or
  signed build. Direct gallery rules are a fragment; never deploy them as the
  standalone ruleset.

### Private hourly staging

The scheduled workflow has a separate, default-off stage. It uses a read-only
Firebase transaction to stage the three featured cursors and up to three newest
eligible Community cursors. The staging file stays in the runner's temporary
directory and is deleted at step exit; no IDs, README changes or assets are
published. The existing anonymous check and static gallery are unchanged.

The stage requires explicit repository opt-in
(`COMMUNITY_GALLERY_STAGE_ENABLED=true`), the protected
`pointify-preview-gallery-readonly` GitHub environment, the exact project via
`FIREBASE_GALLERY_PROJECT`, and an already approved short-lived read access
token passed as `FIREBASE_PREVIEW_READ_ACCESS_TOKEN`. Missing or expired
credentials stop the stage. This draft does not provision or refresh an identity,
so unattended staging needs an approved renewable credential source before
activation. Do not use a broad service-account key or production credentials.
