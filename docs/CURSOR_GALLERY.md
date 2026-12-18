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

Current slice: featured gallery links stay identical to main. The dynamic section is hidden until it can be published safely. See [the direct Firebase candidate](DIRECT_FIREBASE_GALLERY.md); the earlier transport experiments below are historical and not wired into the current plan. No live synchronization, Firebase writes, hosting, release creation or activation.

## Read-only Preview guest query proof

Run `python3 scripts/check-readme-gallery-guest.py` manually. This does **not** run
on a schedule, fetch media, publish, edit the README, or contact the production
project. It sends one credential-free, bounded query against the known Preview
project: guest `designs`, `status == published`, `createdAt DESC`, then Firestore
document name descending for ties, limited to three. It requests only the status
and creation timestamp fields, uses implicit document names in memory to verify
the tie order, and prints only a count or generic unavailability. It never
prints an identifier or URL for an individual design. No authenticated fallback
or stored response is used. This is a [Security Rules guest request](https://firebase.google.com/docs/firestore/use-rest-api#authentication_and_authorization),
not an IAM/Admin request.

The deployed **Preview vector** projection returned two published rows at the
time of validation. That confirms list access and the observed ordering, not
owner hide/delete/restore behavior, the production catalog, data eligibility for
external publication, or a shared order across vector and Expert results.

Run the synthetic guard tests without networking:
`python3 -m unittest discover -s scripts -p test_check_readme_gallery_guest.py`.
They cover ties, fewer than three, empty and denial/malformed/timeout handling.
They do not exercise actual owner state transitions.

## Live publication gates

1. The Expert listing has its own trusted guest contract, separate from
   vector Firestore. The existing public client projection does not expose a
   comparable creation/publication timestamp. A vector-only result cannot be
   advertised as the newest three across the whole community. Require a
   reviewed common ordering contract or an explicit product decision to label
   the result vector-only; do not read the internal Expert index to fill in
   missing data.
2. Verify current anonymous visibility and removal against synthetic data on a
   separate, approved mutable distribution surface. An origin 404 alone is not
   enough: GitHub [proxies and caches rendered external images](https://docs.github.com/en/authentication/keeping-your-account-and-data-secure/about-anonymized-urls).
   Before enabling, test that the rendered image stops serving through that
   proxy, and that old direct download URLs stop serving the removed bytes.
   Do not reuse an old item URL for another design. Previously downloaded or
   independently cached copies cannot be recalled.
3. Only after those gates and the synthetic hide/restore and deletion lifecycle
   pass, add the serialized hourly schedule and a separate reviewed publishing
   step. Missing/denied reads must never republish a cached snapshot. A quota,
   cache, or permission failure is an unavailable gallery, not a demonstration
   that all records are nonpublic.

## Anonymous asset revocation acceptance runner

Use a synthetic, independently approved distribution experiment only. This
runner does not upload, delete, purge, authenticate, or change settings.
For a disposable GitHub release with a `community-gallery-revocation-...`
tag, supply a local JSON manifest with keys `preview`, `github_image`, and
`download`, each containing `url` and the SHA-256 of its fixture bytes.
Use the exact Camo URL observed on a rendered GitHub page, not a constructed
URL. Its encoded source must match the preview URL and both image hashes must
match. Never attach the manifest as a workflow artifact.

1. Run `python3 scripts/verify-gallery-revocation.py published fixture.json`
   with `--readme-url` pointing to the exact rendered README commit URL, to
   establish that all three addresses served the expected bytes and GitHub
   displayed the Camo image and a clickable download in the rendered article.
2. Hide the test cursor, run gallery reconciliation, check the rendered
   README has no matching entry, and run the same command with `hidden` and
   the new README commit URL. Missing, inaccessible or incomplete Markdown
   rendering does not count as successful removal.
   All three original URLs must return 404 or 410, not a quota/error response.
3. Restore with fresh asset names. Verify the restored fixture and check the
   original URLs remain retired. Delete the restored fixture, reconcile and
   repeat with `deleted` using the restored fixture's original URLs.

The test deliberately rejects an origin 404 if Camo still serves the image.
Tests simulate network responses; they do not establish actual GitHub CDN
revocation, Firestore visibility changes, or hourly synchronization.

## Synthetic GitHub release transport result · 17 December 2026

Published only disposable fixture media under a non-latest prerelease tag, then removed the test entry, release, tag and branch. The real rendered test README showed the same-origin GitHub image and download before removal and neither link after removal. GitHub rendered the same-origin image directly rather than generating a Camo URL. The stable latest tag was unchanged during the test.

**Do not use release assets as revocable Community downloads.** Both fixture asset hashes matched before removal. Afterwards, the release record returned 404 and the image path returned 404, but an earlier GitHub CDN redirect continued to return HTTP 200 with the exact original download bytes. Rechecking the ordinary download URL also produced mixed observations (404 and 200). No signed CDN URLs or community content are retained in this repository.

This was a transport test, not proof of the Firebase hide/delete lifecycle, Expert ordering, or an active hourly job. The next candidate must check current guest visibility on each request and must not return a cacheable bearer URL. Leave hourly publishing disabled until all gates are proven.

## Existing Expert Preview origin · 17 December 2026

A single anonymous read of the configured Render Preview catalog returned HTTP 200 and `Cache-Control: no-store`. It returned one eligible row with only the current Android schema: ID, MIME, digest and hotspot. An anonymous GET of that row's existing public media path returned HTTP 200 and `image/png` directly, with `Cache-Control: no-store` and no redirect. No media bytes were retained and there were no server or visibility changes. Three local gateway tests passed for hide/restore, fail-closed legacy ownership and the publication fence.

This is a viable image **origin**, not a verified GitHub thumbnail or download. The old catalog has no publication timestamp and the Android client validates exact keys, so adding fields to that response would break compatibility. Expert's existing index preserves its own publication order but cannot be correctly compared with Vector's timestamps as deployed. The live image response is not a `.pointify` download. Any cross-source ordering or design download needs a separate compatible contract on the existing origin; test the original URLs through origin and GitHub proxy with disposable data before enabling the hourly update.

## Completeness after hiding or deleting Expert cursors

The Expert recent index is a rolling list of up to 20 publication IDs, not an exhaustive list of public designs. Publication drops IDs beyond 20; account erasure can unlink an ID without filling the vacancy. Consequently both a full list with one visible row and a shortened list with one visible row can omit an older eligible cursor. An empty or short response from this index cannot certify a globally empty or short gallery. Do not increase the index length or infer completeness from its current length. For hourly activation, require a dated, bounded ordered scan that can either find three eligible Expert records or positively attest exhaustion; on bounds or uncertain visibility, do not publish a falsely complete list. Keep the Android catalog and its access rules unchanged.

The Android single-design import accepts exact `pointify-profile` JSON with an optional canonical base64 image, not a renamed PNG. The Expert guest image exposes the image and its hotspot, not every field of a full saved profile such as display sizing. A future download must use an explicit mapping with documented defaults and preserve the published image and hotspot; it must pass Android import and the same fresh visibility check on every download. No endpoint is deployed by this draft.

### Vector first-publication clock (Preview review only)

All three Android Vector publish entry points send a Firestore server timestamp in
the same update as draft → published. Hide, restore, ratings and edits must preserve
it. The review rules accept only the server commit time as a new value, never an app
clock, and retain the existing ownership, visibility and deletion checks.

`community/compose_vector_publication_rules.py` patches only the exact reviewed
baseline (verified SHA-256, not proof of current deployment). Do not deploy the
generated output against a different currently active ruleset. After reviewing the
live difference, deploy the compatible rules and append the new composite index
without replacing or deleting current indexes. Deploy them before a build that
writes the new field. Older builds can still publish without the field; do not set
`config/community.requireVectorPublicationTimestamp` until supported publishers
are upgraded. Historical unstamped publications are not ranked, and neither
`createdAt` nor `updatedAt` is used to invent their first publication time.

For a repeatable test, start a new local Firestore emulator with project
`demo-vector-clock` and the generated candidate via `--rules`. Run
`python community/test_vector_publication_rules_emulator.py --port PORT`.
This verifies a real server-generated timestamp, guarded create/publish/restore,
optional legacy compatibility and the query order. Live rules/indexes and the
anonymous revocation path are separate release checks.
