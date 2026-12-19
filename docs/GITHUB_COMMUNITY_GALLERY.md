# GitHub Community gallery

The hourly job reads only Firebase Preview, taking up to three eligible public Vector and Expert rows by their original server publication time. It generates images and .pointify downloads on the GitHub runner. A complete empty result is valid; a failed or incomplete read never alters the public gallery. The three featured cursors are unmanaged and remain unchanged.

Only main's hourly, manual, or deployment run can use the dedicated environment. The Firebase identity is short-lived and read-only. Both Preview publication settings must be active. Set `POINTIFY_GALLERY_GITHUB_PUBLISH_ENABLED=1` in the dedicated GitHub environment to stage publication; otherwise files stay temporary.

When the public list changes, GitHub Actions uploads the new assets to the dedicated `community-gallery` prerelease (not an app release) and writes the generated links to `gallery-update.json` on `automation/community-gallery-candidate`. The protected main branch is updated through a normal PR containing only the managed README section. After that update, the next successful job reconciles the release and removes retired assets. The three featured cursors never change. The gallery cannot invalidate copies already cached elsewhere.
