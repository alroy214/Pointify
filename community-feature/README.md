# Pointify Community feature library

A reusable Android library, not a second app or sandbox. Standalone Gradle settings allow isolated development without changing the root project's settings or app module. Align the plugin/SDK versions with Pointify at integration time and include the library in the root build after #23/#24. No application ID, permissions, Firebase SDK, navigation wiring or release artifacts.

Initial increment: typed gallery model, repository contract, locally loaded page filtering, owner ignore filtering and state-hoisted Material 3 gallery composable with string resources. The screen emits design selection; renderer/preview, publishing, loading/error handling, paging and live repositories are not implemented. No full-catalog search claim. No user data or network operations.

From repository root with the same Android SDK/Gradle versions as Pointify:
```sh
gradle -p community-feature testDebugUnitTest lintDebug assembleDebug
```
The Android build must be verified before integration.
