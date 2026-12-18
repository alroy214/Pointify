# Direct Firebase gallery (Preview candidate)

Issue #260. This replaces the proposed Render delivery for the hourly gallery.
No new host, credentials in GitHub or public access to canonical media collections.

- The trusted writer must publish a bounded index of **opaque candidate IDs** in
  `communityGalleryCandidates/latest` and matching tiny metadata documents.
  Ownership and canonical paths live in private bindings.
- Every candidate from that index is then read as an anonymous Firestore guest.
  Its rules recheck the current canonical publication, its original timestamp,
  and account visibility. No private attributes or media bytes leave the reader.
- The separately documented guest index and private stage are not live. The
  production README publisher uses the Preview guest HTTPS catalog below when
  that transport has been activated. It does not publish a cached or incomplete list.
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

### Existing Render Preview download transport

The existing Preview host can serve these anonymous GET routes using its
existing Firebase Preview server identity:

- `/api/expert/v2/gallery-catalog`: latest verifiable entries only; each entry
  contains an opaque `id`, `type`, and canonical `publishedAt`.
- `/api/expert/v2/gallery/{id}/preview`: validated SVG or the stored Expert PNG.
- `/api/expert/v2/gallery/{id}/download.pointify`: a portable attachment.

Each request uses a fresh read-only snapshot. The opaque ID binds to the
publication, and eligibility is checked again before the masked payload read.
File routes only resolve entries currently eligible in the latest-three window.
No render worker, signed URL, redirect, or hosting addition is needed. The
routes require the existing Preview mount, `POINTIFY_GALLERY_DOWNLOADS_ENABLED=1`,
and an enabled `config/communityGallery` document alongside the existing public
Community and Expert flags. Until deployed and enabled, these routes are not live.
Link to Community previews instead of embedding cached copies in the README.

### Hourly README publisher

The separately gated `COMMUNITY_GALLERY_PUBLISH_ENABLED=true` job runs on
the existing hourly schedule from main. It uses the fixed HTTPS Preview
catalog and the existing server identity indirectly as a guest, with **no
Firebase credentials in GitHub**. It updates only the marker block in
`README.md` and commits only when eligible entries change. Invalid, denied,
or incomplete responses leave the file untouched; an authenticated valid
empty result is not required, since the public endpoint returns an explicit
empty list only on a successful fresh snapshot.

Community previews are links, not inline images copied through GitHub's
image cache. Git contains the opaque public links only, never cursor payloads.
The existing three fixed samples, application update feeds, and release
workflow are unchanged. Do not enable the job until the configured Preview
origin can serve both public routes and reject the same direct URLs when
a candidate is hidden or erased. GitHub branch protection still applies.
