# Preview: one Expert publication at a time (#315)

This candidate combines the hosted V2 visibility transaction with the mounted Studio
Community status action. The Studio action requires the current verified account, the
same local revision, the linked job and publication ID, and an explicit capability
from the server. The signed-in owner can check a hidden item without downloading its
public bytes. Hiding or publishing again preserves the approved bytes and original
public ID. This does not apply to provider presets or change account visibility.

Leave `config/expertRecipeQueue.individualVisibilityEnabled` off until the intended
Preview service is running this gateway and the deployed reader/rule matrix is proved.
Verify guest catalog/PNG and any projection, social, or alternate ingress readers:
they may not return hidden media, treat a rating as visibility proof, or make a
second V2 ID. Verify native erasure still holds account fences and counts both visible
and hidden canonical publications. This draft does not modify live Firebase rules.

On the separately deployed main gallery, `scripts/firebase_gallery_sources.py`
checks `publicationVisibility` during catalogue enumeration and again before a
verified profile is packaged. GitHub images and downloads are snapshots, not the
live media route: they are retired after the next snapshot PR is applied and asset
reconciliation completes, not as part of the visibility transaction. Do not promise
instant revocation of existing GitHub assets or already downloaded copies.

Preview acceptance: with two synthetic owner publications, hide one through Studio;
confirm the live catalog and same direct PNG stop serving it and the sibling stays
available, reject a non-owner mutation, then publish again and see the same ID and
bytes. In the hourly gallery, confirm hidden-entry retirement on a new trusted
snapshot. Keep server and feature-flag changes out of a code-only integration.
