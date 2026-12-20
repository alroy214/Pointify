# Full community cursor library: read-only delta proof

This is a prerequisite for event-driven reconciliation, not automatic public
publication. The existing protected read-only verification workflow can
optionally prove the delta. No action in that proof writes to GitHub, Firestore
or Render. Do not use a dispatch body as proof of state.

1. Verify the exact existing main workflow, repository and OIDC environment.
   Read a complete authorized canonical Render library bundle, including exact
   original PNG/profile pairs and current guest/ownership proofs. Partial,
   malformed and unauthoritative results are not an inventory.
2. Read the already moderated cursor-page inventory at exact main and the
   pinned public prerelease's complete GitHub asset listing. A valid existing
   creators folder is layout only; creator pages and unclassified old assets
   do not identify what is safe to retire.
3. Detect new/stale cursor pages, missing canonical bytes, and stale direct
   downloads separately. A mismatch for a current named asset stops the proof.
   Recheck the release inventory, main and fresh exact canonical manifest
   before returning aggregate counts. The proof emits no selectors, filenames,
   raw IDs or file bytes. It is not a lock between Firestore and GitHub.
4. Keep the protected manual publishing boundary for any write. A later
   approved writer prepares new assets nonpublic, rechecks exact complete
   current scope, confirms all approved asset digests and uses a normal
   moderated docs change. Do not broaden the existing owner-only writer or
   automatically overwrite or delete assets from this read proof.
5. A hide/delete that unlists a cursor page **does not revoke its direct
   release download**. A separate explicitly authorized retirement operation
   must verify the most recent eligibility and prior managed ownership of each
   exact release asset, safely retire it under the write boundary, and verify
   both the public page and original direct URL. Existing copied/cached files
   cannot be recalled. This proof reports old reachable asset names as counts
   only and performs no retirement or cleanup.

Requirements remaining: machine-to-owner moderation handoff; native
publish/hide/account-erasure event coverage; and separately approved public asset
mutation authority. No new service, schedule, payment, secret or permissions.
