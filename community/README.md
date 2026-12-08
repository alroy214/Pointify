# Pointify Community | foundation

Local-only prototype for [#26](https://github.com/alroy214/Pointify/issues/26). This directory is independent of the Android app. The owner has created separate Production and Preview Firebase projects and registered Android apps. No live database deployment, billing activation, root-app integration or community admission is authorized. See [FIREBASE_SETUP.md](FIREBASE_SETUP.md).

## Non-negotiable constraints

Use a separate Firebase **Spark** project, no billing account, no Cloud Storage or Cloud Functions. Keep the local studio fully functional without network or account. No analytics, tracking, private-library sync or device diagnostics. If free quota is exhausted, the community may become unavailable. Never silently upgrade to Blaze.

## Pilot data model

| Path | Purpose |
| --- | --- |
| config/community | Admin-only switches: enabled and writesEnabled (booleans) |
| members/{uid} | Admin-only pilot admission: active (boolean), expiresAt (Firestore timestamp) |
| profiles/{uid} | Explicit public display name and bio, readable by admitted members |
| profiles/{uid}/blocks/{targetUid} | Private one-way creator ignore; client-side filtering, not access control |
| designs/{uid}_{slot} | Ten slots per member, exact versioned design metadata; draft → published → hidden |
| designs/{id}/payload/icon | Optional PNG bytes, max 50 KiB, fetched separately |
| designs/{id}/stars/{uid} | One star per member per design, no self-stars |
| designs/{id}/comments/{uid} | One editable comment per member per design |
| designs/{id}/reports/{uid} | One private report per member per design, admin review |
| designs/{id}/commentReports/{uid} | One private comment report per member per design, admin review |

Use Firebase Auth UIDs (no email, phone number, token or device identifier in public documents). Pilot profiles and comments are visible to admitted members; clearly disclose this. No client can administer memberships or the kill switch. Admission requires a verified email claim, active membership and an unexpired administrator-set timestamp. Missing, malformed or expired membership fails closed. Refresh Auth ID token after verifying email. This does not inspect device state. A published design's rating is updated exclusively with the caller's own star in an atomic two-document write. A draft is private to its owner. A published design is immutable except hiding it; hidden slots cannot be reused without trusted administrative cleanup. This avoids reassigning reactions to different designs. Administrators use the console/authorized tools; admin SDKs bypass rules and require separate access control.

## Publishing and browsing

1. Create a draft with exact supported shape/colors/geometry. Use server timestamps for createdAt/updatedAt. No local ID, settings or profile file path.
2. For images, normalize and verify a static visible PNG locally, cap at 50 KiB and write the binary payload. Rules enforce size/type, not PNG decoding. Treat all downloaded content as untrusted; use the hardened local importer/decoder after reconstruction of the portable design. Do not execute embedded data.
3. Publish by changing only status and updatedAt. The rules validate image presence against the final atomic write state. Icon mutations are only allowed while the parent remains a draft; publishing and changing/deleting the icon in the same batch is denied. Publish as a separate operation. Fetch published designs with where(status == published), orderBy(createdAt, desc), limit(20), and cursors; add category equality for category feeds. Fetch image bytes only on demand; no realtime listeners for gallery.
4. Hide a design to remove it from public reads. Previously downloaded copies cannot be recalled. Draft and hidden cleanup, account deletion and moderation require trusted admin operations; deleting a parent document does not remove subcollections. Do not enable public registration until these processes are implemented.

## Explicit limitations / public-release blockers

- The emulator rules are a closed pilot, not production-ready. Device integrity and store licensing are not admission requirements. No Play Integrity provider or App Check enforcement is used. Review quota-abuse exposure before admitting testers; Auth and Firestore rules do not establish client authenticity.
- Firebase Rules cannot decode images, do general per-user rate limiting, detect all spam, or prove one account per person. The ten slots and UID-keyed actions limit unique documents, not repeated writes, reads or collusion. A malicious member can exhaust quota. Disable access if needed; no billing fallback.
- Stars are private. Rating is a nonnegative integer initialized to zero, including in drafts. Published ratings may change only by +1/-1 together with creation/deletion of the caller's unique star; no self-stars. Popularity feeds query published designs ordered by rating descending then createdAt descending (optionally by category). Download metrics, full-text search and automated moderation remain deferred. The rating rules require emulator verification; they do not prevent collusion or fake accounts.
- No live gallery or authorized live deployment has been verified. Preview Auth configuration is owner-confirmed; demo account-deletion and moderation rehearsals exist, with a guarded local account-deletion tool. No production moderator UI. Before real users: validate all rules against the emulator, test adversarial imports, design deletion and reporting workflows, review privacy/UGC policies, set up Auth and verify admission controls, manually verify Spark and quotas. Use a demo project for emulator tests only.

## Local verification

Install Node.js, Java and the Firebase CLI locally. From this directory, run npm install, then npm test. The test script starts the Firestore emulator with a demo project ID; no deployment or production connection. This suite is intentionally not wired into Android CI.

References:
- https://firebase.google.com/docs/projects/billing/firebase-pricing-plans
- https://firebase.google.com/docs/firestore/quotas
- https://firebase.google.com/docs/firestore/security/rules-conditions
- https://firebase.google.com/docs/firestore/security/rules-query
- https://firebase.google.com/docs/auth/android/start

## Portable profile contract

The dependency-free reference mapper in `src/profile-contract.mjs` converts an already strictly parsed portable profile to draft metadata and separately returns canonical Base64 for the icon. The eventual client must decode it into Firestore Bytes, enforce the 50 KiB limit after normalization, validate static visible PNG content, and use the existing Android importer for downloaded designs. The reverse mapping includes only the portable design fields; creator identity, descriptions and social metadata remain separate. It refuses hidden/draft records and inconsistent image presence. It does not accept raw JSON or replace the native strict duplicate-key/UTF-8/image checks. No upload or native apply is performed.

Run `npm run test:contract` with Node.js; no npm install, emulator or live service is needed for this test. The emulator rules suite is still required separately.

See [pilot operations and launch gates](OPERATIONS.md) for the proposed moderation, account deletion and ranking design. Chronological browsing remains available alongside the proposed star-ranked feed. No aggregation service is required.

### Atomic rating writes

For a published design, add/remove `stars/{uid}` and increment/decrement `designs/{id}.rating` together in one batch (or transaction). Never update either independently. The rules validate both directions and the before/after state. The author cannot vote on their own design. Hidden designs are frozen; account deletion or moderation requires trusted administrative cleanup with matching counter corrections on remaining published designs. Rule reads and both writes consume Spark quota. No live deployment. Verify the rule access-call budget and concurrency in the emulator before launch.

### Quota incident modes

`enabled: true, writesEnabled: true` permits admitted operations. `enabled: true, writesEnabled: false` preserves admitted reads but denies normal client mutations (including rating batches, reports and icon writes). Missing or malformed writesEnabled also denies normal mutations. Owner profile/comment/ignore deletion and admitted creator hiding remain possible as safety exceptions. `enabled: false` denies admitted reads and writes; owner cleanup exceptions remain. This is manual incident containment, not a rate limit or guarantee against quota exhaustion. No device-integrity criteria.
