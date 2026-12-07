# Pointify Community feature library

A reusable Android library, not a second app or sandbox. Standalone Gradle settings allow isolated development without changing the root project's settings or app module. Align the plugin/SDK versions with Pointify at integration time and include the library in the root build after #23/#24. No application ID, permissions, Firebase SDK, navigation wiring or release artifacts.

Initial increment: typed gallery model, repository contract, locally loaded page filtering, owner ignore filtering and state-hoisted Material 3 gallery composable with string resources. Gallery and details now expose injected preview slots, stable selection with ignore/missing-design checks, loading/error presentation, and explicit local-preview/report callbacks. The actual shared studio renderer and validated portable import, publishing, paging and live repositories remain unimplemented. Do not duplicate the native pointer geometry or treat a callback as a download/apply operation. No full-catalog search claim. No user data or network operations.

From repository root with the same Android SDK/Gradle versions as Pointify:
```sh
gradle -p community-feature testDebugUnitTest lintDebug assembleDebug
```
The Android build must be verified before integration.

Social increment: state-hoisted star/comment controls, creator profile presentation and typed repository contract. No client-set counter or acting UID; authenticated adapters must enforce atomic votes, ownership, bounded pages and ignore policy. The current panel expects one bounded comment page. It emits requests only; actual persistence, user-session handling, and trusted moderation execution remain pending.
