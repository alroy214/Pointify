# Application update checker

Independent feature branch from main. Scope: manual stable-channel update discovery in Settings > About; Preview links to the release list without comparing against stable. Enabler and model pack update management are separate. No automatic downloads, installer permissions, background polling, telemetry, or mandatory account.

Use GitHub's public latest stable release endpoint over HTTPS, validate release flags, numeric stable tag and matching main APK name. Compare installed version numerically, not lexically. Open a fixed official release-page URL only on user action. The Android installer enforces signer continuity when a user installs an update separately. The checker does not verify a downloaded APK because it does not download one. Network failures, rate limits, malformed responses must be recoverable. Internet permission and privacy disclosures updated for this feature.

Acceptance pending: exact-head compilation/lint/static checks, stable version comparison tests, release metadata parsing on Android, actual Settings UI and offline/error behavior, Preview isolation, and physical verification against current GitHub Releases. No claim that the implementation has passed CI yet. Automatic checking, download/install and Enabler version discovery are explicitly out of this initial scope.
