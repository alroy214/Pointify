# Pointify Nano Sandbox (#31)

Independent experimental Gradle application. Not included in the production Gradle settings and does not depend on Pointify's editor or pointer engine. Install beside Pointify under com.alroy.pointify.nanosandbox. No signing or production dependency changes.

With JDK 17, Gradle 9.3.1 and Android SDK 37.0 installed, from the repository root:

    gradle -p experiments/nano :testDebugUnitTest :lintDebug :assembleDebug
    adb install -r experiments/nano/build/outputs/apk/debug/nano-debug.apk

The APK filename may differ; inspect the output directory if necessary. The isolated `Pointify Nano sandbox` workflow runs only on the experimental branch for sandbox changes. It builds, runs unit tests and lint, inspects the APK package/minSdk/permissions, and uploads a debug APK with SHA-256 only after these gates pass. No production signing, release publishing or emulator matrix is involved. Build and tests remain unverified until the exact run succeeds.

Open the sandbox and check availability. Download only on explicit request; Google system downloads may need internet. After setup, test generation in airplane mode. Check the model name, time to result and whether the candidate passes validation. Try on locked Samsung hardware, Pixel, and an unsupported device. Cancel during generation and download; cancellation stops the app's coroutine, not necessarily system-managed download. No model fallback, explicit app internet permission, telemetry, persistence, pointer apply or automatic save. Inspect merged manifest and actual traffic before claiming offline/privacy verification.

Candidate fields mirror the documented vector subset of Pointify v1. A narrow parser rejects unknown, duplicate, missing, coerced and out-of-range fields. The sandbox displays candidate data only; preview rendering and integration await #23. It deliberately avoids experimental typed schema/KSP dependencies until hardware feasibility is verified.

Official reference: https://developers.google.com/ml-kit/genai/prompt/android/get-started
