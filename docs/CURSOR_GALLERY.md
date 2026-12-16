# README cursor gallery

Tracks #260; integrate the reviewed change in #254.

## Featured cursors

The three original color/shape combinations use the documented version 1 portable profile schema. SVG previews reproduce the existing renderer geometry and stroke-to-size conversion. Only these official assets are stored in Git. Importing a profile adds a local design, without applying it.

## Hourly Community synchronization (remaining work)

No GitHub Pages, Firebase Hosting, new backend, Blaze, or GitHub credential inside the Android app. Use the existing guest-visible Firebase catalog; do not use privileged Firebase credentials or change rules to bypass visibility. Preview and production must remain separate.

- Schedule once per hour (off the hour to reduce scheduling congestion), plus manual dispatch. Serialize runs. A scheduled workflow runs on the default branch and can be delayed or disabled after 60 days of inactivity; do not rely on a precise one-hour SLA.
- Query the three newest eligible currently published entries, with deterministic tie ordering. The app currently queries vector designs by status=published and createdAt descending, while Expert publications have a separate catalog. Verify the effective live guest query and category coverage, including owner hide/delete, before using it. Three reads per poll is an estimate for the vector query alone (72/day); additional config, profile, media and category reads count separately.
- Render only validated public payloads. Never copy account identifiers, names, free text, private data or community cursor payloads into commits, workflow logs or CI artifacts. Do not embed user content in SVG, Markdown, or filenames supplied by users.
- Verify a revocable preview/download transport first. One candidate is a dedicated mutable non-APK GitHub release with opaque asset names, never selected by the updater. It requires separate review/approval and validation that anonymous README images display and removed assets stop serving. GitHub's image proxy/CDN and independent downloads may retain copies; do not promise permanent recall. No release asset or GitHub Pages site is created by this PR. If no suitable revocable transport exists, leave the dynamic section unavailable rather than placing user assets in Git history.
- Before replacing the gallery, recheck the selected records against guest visibility. Remove inaccessible items and obsolete assets; empty is valid. A denied or invalid response must not be interpreted as success or used to republish cached content. Update only the delimited section and only when content changes; do not invent fillers.
- Test with synthetic guest-visible records: publish, edit, hide design, hide account, restore, delete design, account deletion, zero/fewer than three, deterministic ties, failed/denied queries, overlapping runs, obsolete asset cleanup, actual anonymous preview/download, and existing update-feed isolation. A successful test must verify old URLs after removal; previously downloaded copies cannot be recalled.

Current slice: static featured gallery and explicit unavailable state for the community section. No live synchronization, Firebase writes, hosting, release creation or activation.
