# Application update checker

Independent PR from main. Settings > App updates offers Stable and Preview discovery for the main application package. Stable is the default. Stable releases use existing vX.Y.Z tags, non-prerelease metadata and Pointify.X.Y.Z.apk. Main development previews use main-preview-vX.Y.Z tags, prerelease metadata, the same main APK name/package and permanent main signer. Manual dispatch of signed-apk.yml can select preview; ordinary main pushes retain existing stable behavior until the owner approves changing release policy. Both use the same monotonic main build version sequence. Do not offer downgrades when switching to Stable.

Existing pointify-pr-* Preview releases are isolated development builds with com.alroy.pointify.preview and a different signer. They must never be presented as updates to main or mixed with the main preview channel. A PR Preview installation can browse the release list separately; automatic same-PR discovery is not part of this scope. Enabler and model packs stay independent.

The checker reads up to 300 public HTTPS releases, validates the channel/tag and exact uploaded official APK URL, sorts numeric versions and shows up to 12 eligible releases with bounded plain-text notes. The last successful result is cached separately for each channel. Update now opens the exact official asset in the browser; Pointify does not install or inspect the downloaded APK. Android enforces package, signer and downgrade rules on installation; published SHA-256 verification and an in-app verified installer are not implemented. PR Preview can inspect Main release notes but cannot install Main updates or schedule checks.

Automatic checks are opt-in, daily or weekly, Wi-Fi-only by default, using one persisted JobScheduler job with a network constraint and no permanent service. Notifications are opt-in and deduplicated by channel/version; API 33+ permission is requested only on opt-in. The notification opens MainActivity; integration into the centralized notification controller and direct Settings deep link (#62) remains pending. The Galaxy Store candidate does not compile or package the GitHub updater, its manifest service, resources, or updater-specific permissions. See the [distribution checklist](GALAXY_STORE.md) for the separate candidate and remaining review gates. No background downloads, silent installation, telemetry or automatic downgrades.

Acceptance pending: exact-head CI, channel selection, malformed metadata, stable/preview isolation, no downgrade, network errors and physical UI verification. No main preview has been published by this PR. The workflow change is a proposal in the PR, not an active production publishing change. Automatic main-push Preview versus manually published Stable is a separate policy decision.

## Custom source (regular distribution only)
Choose Custom in App updates, enter a public HTTPS JSON manifest URL, then Save source. Galaxy Store builds (pointifyStore=true) omit both the official and custom updater code, resources and service; isolated PR Preview can inspect Custom metadata manually, but cannot install Main updates. Stable remains the default. No new permissions or dependencies. Both manual and opt-in scheduled checks use the saved URL. No credentials, query strings, fragments or HTTP redirects are accepted for metadata. Browser links are supplied by the manifest and are not inspected or installed by Pointify. Source changes isolate the cached result and notification deduplication; an old request cannot publish a result for a newly selected source. Custom links and manifests are not trusted signatures: Android enforces signature continuity for actual updates; another package is not an update. Never enter private tokens in URLs. The custom channel compares numeric versions and does not offer older/equal versions.

Host this JSON at any compatible HTTPS host (GitHub raw files, static host, own server). Example only; replace URLs and sizes with real values:

```json
{
  "schema": 1,
  "packageName": "com.alroy.pointify",
  "releases": [
    {
      "version": "0.3.0",
      "title": "Pointify 0.3.0",
      "notes": "Release notes",
      "published": "2026-12-09",
      "bytes": 5000000,
      "downloadUrl": "https://example.org/Pointify.0.3.0.apk",
      "releaseUrl": "https://example.org/releases/0.3.0"
    }
  ]
}
```

The manifest package must match Main, versions must be unique numeric triples, byte sizes positive and release/download URLs HTTPS. A raw APK URL or arbitrary GitHub repository URL alone is not a release manifest. Custom distribution must maintain Main signature continuity to update existing installs. No changes to signing or release workflows in this increment. Checks cover manifest package identity, duplicate versions and source isolation. Android device checks for switching sources mid-check and scheduled custom checks remain separate.

## Simplified settings experience (owner feedback)

The update section is a standard inline Settings panel, not a full-screen dialog or separate activity. It shows installed version and actual build channel (unknown for unmarked builds), exactly three choices, a URL field only for Custom, one Check action, and the latest eligible server version. Checking a valid Custom URL saves it. No release history or automatic controls in this panel; legacy opt-ins are disabled on entry rather than hidden while running. The existing notification/scheduling infrastructure is retained for the separate #62 design. A PR Preview can inspect Main metadata without downloading/installing Main APKs. Main update action still opens the exact APK in the browser for user-confirmed installation; a verified in-app installer is not implemented. No downgrade, signing identity or Galaxy Store isolation changes.
