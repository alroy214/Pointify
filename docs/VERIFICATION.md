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
