# Expert visibility on Firebase Preview
The Android account action updates the existing vector marker, eligible vector
slots, and the SHA-256-keyed Expert projection in a single transaction. It does
not rewrite media bytes or manually retracted posts. The native Spark Expert
board already checks the vector marker per publication; its shared preset
registry is not an account publication. Existing V2 hosted public reads, feed,
and publish operations already consult the Expert projection.

Before rolling out the paired app and rules, confirm the Preview hosted readers
use the projection and require attributable media. Audit historical ownership
using verified records; never infer it from display metadata, and do not set
`config/expertRecipeQueue.requireAttributedPublicMedia` until known legacy
publications have trustworthy attribution or have been intentionally retired.
Existing operator-held, unrecognized, or erasing records are not client-writable.

Compose the overlay onto the current exported Preview rules with
`scripts/compose_preview_expert_owner_visibility.py` and the verified export
hash. It is not a standalone ruleset. Pair rollout with the updated app; after
the rules change an older app's partial hide/show write is denied rather than
falsely reporting that all account publications were hidden. No change to
private backups, Auth, signing, billing, or hosted deployments is included.
