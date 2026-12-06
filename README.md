# Pointify | Custom Mouse Pointers

Samsung-first Android 15+ native pointer design application. Independent implementation informed by the observed Samsung OEM API; the system renders the pointer. No Accessibility, overlay, mouse interception, INTERNET permission or background service.

Development preview 0.2.0-dev. Includes customizable app colors and layout, local designs, favorites, image import, precise editing, and native Apply/Restore. Choose a screen on Home and use the 1× to 2× external screen size factor before applying. The resulting pointer size is system-wide. Automatic Smart Transition and root are planned.

Browse Windows-style, Samsung-style, iOS-style and studio pointer designs under Pointers. Settings includes an optional Remouse on boot switch to reapply the last pointer and size after Android starts.

Build with JDK 17, Android SDK 35 and Gradle 8.11.1: gradle :app:lintDebug :app:testDebugUnitTest :app:assembleDebug. CI verifies build, lint, unit tests and instrumentation. Permanent signing is pending; no distributable APK or official release yet.

Source review and standalone model test are not Android build verification. Physical Samsung and visual validation pending. API detection does not guarantee firmware compatibility. All changes require PRs, checks and Eitan's explicit approval before merge. Public review repository; project license and release publication pending.
