# Verification

## Automated checks

- Android Gradle build, lint and unit tests.
- Phone and tablet instrumentation on representative Android API levels.
- Optimized Release APK installation, navigation, settings and cold-relaunch smoke tests.
- Exact-commit CI gating, permanent signing certificate verification and SHA-256 release checksums.

## Physical-device checklist

Record the model, Android version, One UI version, app version and channel.

- Native Apply and Restore across apps; contextual pointers and force-stop behavior.
- Native Preview in Customize: countdown beside Preview, inline Cancel, automatic rollback after five seconds, leaving the app, and preservation of the last persisted request. Verify system-default and custom-pointer rollback; process termination is a known limitation.
- Tablet and external-display sizing, DeX and Samsung Multi Control transitions.
- Touch, S Pen and mouse input remain unaffected.
- Optional reapplication after restart.
- Verify that selecting, editing, saving and leaving a library design without Apply do not change the Home pointer; test explicit Apply and discard confirmation.
- Design Save, Save as new, Import design, Export, Share and Remove, including custom images. Verify built-in designs cannot be removed or overwritten.
- One-off import validation: valid vector and image round trips, duplicate and unknown fields, incorrect types, unsupported values, invalid UTF-8/Base64, malformed or invisible images, and attempts to supply existing design IDs. Rejected files must not change the library or the native pointer.
- Verify full-row toggles and section expansion; unavailable editor actions are hidden. Cancel both reset dialogs; verify settings reset preserves designs and factory reset removes Pointify-local data without deleting external exports.
- Updates preserve local profiles and use the same signing certificate.

Emulator success is not proof of OEM-native support. Report device-specific behavior rather than inferring firmware compatibility from Android version alone.

## Preview integration acceptance

Use the signed [#95 Preview 605](https://github.com/alroy214/Pointify/releases/tag/pointify-pr-95-49148227285-1) from commit `a7d9b67` for this checklist, not a CI/debug APK or a standalone feature build. For later builds, record the exact signed artifact and its source commit. Use disposable designs and a verified Preview test account; do not use Production data for this checklist.

- **Studio and hardware:** Check navigation between Community and Pointers without a Home flash, plus Settings → Pointers. On Samsung tablet hardware, attach and detach the external display; check size, hotspot, clicks, native Apply/Restore, and input continuity across displays.
- **Community:** Verify guest browsing and account sign-in; confirm a verified author can star their own eligible published design once and tap again to undo. Keep imported images and GIFs ineligible for public publication.
- **Backup:** Back up a disposable design, then restore it. Confirm the data remains account-scoped and restoration does not implicitly apply a pointer.
- **Expert on supported ARM64:** Download the model pack and generate a transparent PNG and an animated GIF. Try the GIF as the native cursor outside Pointify, then restore. For each eligible PNG/GIF, validate the private server-rendered review, explicit publish confirmation and guest playback. Do not count a local or linked-animation preview as a native cursor or a live publication pass. Independently verify that the same publication request can recover through Render if Vercel is unavailable.
- **Account privacy:** Native Hide/Restore is disabled in this build. Do not count source or emulator proof as live acceptance. Permanent account deletion is inactive and tracked separately in [#212](https://github.com/alroy214/Pointify/issues/212); it is not part of this tablet checklist.
- **Update:** Use a compatible signed upgrade and confirm local designs remain intact. A canceled installation must not count as a successful update.

Record exact build, device, and environment for each result. Emulator success, server rehearsal and physical tablet acceptance are separate results.
