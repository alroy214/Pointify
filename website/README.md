# Pointify website

Canonical public site: https://pointify.web.app/ and https://pointify.web.app/gallery.

This directory contains the public Firebase Hosting source, not community data. The gallery reads public data only from Firestore; Render may notify the site of committed changes but cannot serve gallery data. Featured samples remain separate GitHub release downloads. Preserve existing access, privacy, visibility and deletion controls.

## Development and deployment

Review website changes in the same repository as the Android app. Validate the exact public files, responsive UI, existing routes and affected gallery behavior in a Hosting preview channel before publishing the production site. Deploy only the Pointify Hosting site in project pointify-community-preview. Keep one authorized deployment route; do not enable a separate competing writer. No credentials belong in this directory.

The imported baseline matches the current published product website. The extended author pages, package downloads, Firestore update signal and native publication acceptance are still separate pending work; do not confuse this source import with a completed migration.
