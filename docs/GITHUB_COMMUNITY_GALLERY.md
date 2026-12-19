# GitHub Community gallery

The hourly job reads only Firebase Preview, taking up to three eligible public Vector and Expert rows by their original server publication time. It generates images and .pointify downloads on the GitHub runner. A complete empty result is valid; a failed or incomplete read never alters the public gallery. The three featured cursors are unmanaged and remain unchanged.

Only main's hourly or manual workflow can use the dedicated environment. The database connection uses a short-lived, read-only identity with no stored key. Both Preview publication settings must be active. Without the environment variable `POINTIFY_GALLERY_GITHUB_PUBLISH_ENABLED=1`, all files stay temporary. With it, assets are attached to the dedicated `community-gallery` prerelease (not an APK release), the managed README section is refreshed, and old assets are deleted after that refresh. Removal occurs on the next successful refresh; this mechanism cannot invalidate already cached copies.
