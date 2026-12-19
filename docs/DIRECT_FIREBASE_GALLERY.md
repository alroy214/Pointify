# Direct Firebase gallery (Preview candidate)

Issue #260. This replaces the proposed Render delivery for the hourly gallery.
No new host, credentials in GitHub or public access to canonical media collections.

- The trusted writer must publish a bounded index of **opaque candidate IDs** in
  `communityGalleryCandidates/latest` and matching tiny metadata documents.
  Ownership and canonical paths live in private bindings.
- Every candidate from that index is then read as an anonymous Firestore guest.
  Its rules recheck the current canonical publication, its original timestamp,
  individual Expert visibility, and account visibility. No private attributes or media bytes leave the reader.
- The separately documented guest index and private stage are not live. The Firebase-only checker deliberately does not touch the README until there is
  a supported direct public preview/download path. It does not publish a cached or incomplete list.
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

### Rules review and public delivery

Use `community/compose_direct_gallery_rules.py` to insert the fragment in an
exact reviewed Preview baseline after checking its SHA-256. The composer never
deploys the candidate. Run `community/test_direct_gallery_rules_emulator.py`
against a disposable loopback Firestore emulator started as
`demo-pointify-gallery` with the composed rules. The synthetic fixture exercises
anonymous exact GET for Vector and Expert, no list or client writes, private binding
denial, immediate hide/erase denial, deletion, and the gallery config switch.

The scheduled Firebase-only workflow checks public metadata but does not write
the README. Rules alone do not populate the index: the protected Preview writer
must apply a current transaction through `project_current_preview_gallery`. Its
default is dry-run. The app's existing catalog and static samples are separate.

Anonymous Firestore REST GET returns JSON metadata, not an image or attachable
`.pointify` file. Do not put a Firestore metadata URL behind a download label,
write revocable Community payloads into Git history, or reintroduce a Render
fallback. Public preview/download still needs a verified rules-backed serving
path on Firebase that uses fresh eligibility and does not issue persistent
download tokens. No additional hosting service or billing is configured here.

### Expert per-cursor visibility

The exact metadata GET also checks the existing canonical Expert visibility
marker (#315). Hiding denies that same entry without changing its original
publication status or its sibling. The approved entry can reappear at its same
ID after republishing, subject to the ordinary account and erasure guards.
Only the explicitly visible marker or a missing legacy marker is accepted.
This adds no guest entitlement, media path, catalog writer or deployment.
