# Pointify Nano Sandbox (#31)

Independent experimental Gradle application. Not included in the production Gradle settings and does not depend on Pointify's editor or pointer engine. Install beside Pointify under com.alroy.pointify.nanosandbox. No signing or production dependency changes.

With JDK 17, Gradle 9.3.1 and Android SDK 37.0 installed, from the repository root:

    gradle -p experiments/nano :testDebugUnitTest :lintDebug :assembleDebug
    adb install -r experiments/nano/build/outputs/apk/debug/nano-debug.apk

The APK filename may differ; inspect the output directory if necessary. The isolated `Pointify Nano sandbox` workflow runs only on the experimental branch for sandbox changes. It builds, runs unit tests and lint, inspects the APK package/minSdk/permissions, and uploads a debug APK with SHA-256 only after these gates pass. No production signing, release publishing or emulator matrix is involved. Build and tests remain unverified until the exact run succeeds.

Open the sandbox and check availability. Download only on explicit request; Google system downloads may need internet. After setup, test generation in airplane mode. Check the model name, time to result and whether the candidate passes validation. Try on locked Samsung hardware, Pixel, and an unsupported device. Cancel during generation and download; cancellation stops the app's coroutine, not necessarily system-managed download. No model fallback, explicit app internet permission, telemetry, persistence, pointer apply or automatic save. Inspect merged manifest and actual traffic before claiming offline/privacy verification.

Candidate fields mirror the documented vector subset of Pointify v1. A narrow parser rejects unknown, duplicate, missing, coerced and out-of-range fields. The sandbox displays candidate data only; preview rendering and integration await #23. It deliberately avoids experimental typed schema/KSP dependencies until hardware feasibility is verified.

Official reference: https://developers.google.com/ml-kit/genai/prompt/android/get-started

## Size experiment and future UX

The sandbox CI builds debug and an R8/resource-shrunk, debug-key-signed optimized APK, runs both variants' unit tests and lint, validates manifests/signatures, and reports actual APK bytes and compressed component categories. Both APKs use the same sandbox app ID; CI debug certificates may differ between runs, so uninstalling the old sandbox may be necessary. Never use this signing for production. Test optimized inference on physical hardware before integration. Compare production baseline and AI-enabled release builds from the same revision/toolchain later to measure actual incremental size.

Production UX direction (#31): a single Generate with AI entry in the editor; check capability automatically, show a concise one-time model preparation/download confirmation only if necessary, progress and cancel, then an editable preview. No manual availability checks, provider selection or raw JSON. Unsupported devices retain manual editing. Begin with supported vector parameters, then evaluate bounded layered procedural geometry (no arbitrary SVG/code, external images, or bundled model) if needed for richer original designs. Any schema expansion requires renderer/validation/format compatibility review after #23 and explicit tests; no production integration in this branch.

## Optimized runtime compatibility experiment (0.2)

The owner observed a generic Nano failure on the original optimized build after successful debug inference. Chromium's R8 build source identifies ML Kit GenAI Prompt ServiceLoader limitations (b/538647947). This candidate protects only the GenAI prompt/common SDK namespaces and standard protobuf-lite generated messages; it keeps R8 and resource shrinking enabled for the rest of the app. These are provisional sandbox compatibility rules, not proof that ServiceLoader or protobuf caused the observed failure. Check the new APK size, compare the optimized and debug versions from the same run on the same device, and verify generation in airplane mode. If optimized inference still fails, report the operation stage, exception type and numeric code from the diagnostic UI. Narrow/remove provisional rules once the failure is isolated. CI success alone does not establish runtime success. No INTERNET permission or production changes.

## Permanent signing handoff

CI now assigns a globally increasing candidate versionCode from the workflow run number and attempt. Debug and optimized candidates share that code and remain disposable test-key builds. The trusted publisher on main signs both using a separate pinned Nano certificate; no production/Preview signing credentials enter the experiment. The candidate ZIP is an internal transfer, not the user download. The publisher distributes raw APKs and fresh checksums only after validation. The existing debug-signed sandbox requires one final uninstall before moving to the permanent key. Do not treat the candidate as a permanently signed update. The publisher and signing environment must be configured before signed downloads become available.

## Real APK runtime gate

The user reported an INITIALIZE failure on the permanently signed optimized APK from run 47953329642. Unit tests use a fake provider and cannot exercise real ML Kit linkage or R8. CI now launches the exact debug and optimized candidate APKs on one API 35 emulator, installs the second over the first, and requires the real app to reach a valid availability status (including unavailable on unsupported hardware). INITIALIZE or other failed states, crashes, and missing completion fail closed before staging signing candidates. This smoke test does not require the model and cannot verify real-device inference; physical-device signed Debug versus Optimized A/B, exact diagnostic type/code, and offline generation are still required. No speculative SDK changes or broad keep rules in this commit. Google documents initialization and availability separately at https://developers.google.com/ml-kit/genai/prompt/android/select-model.

## Component discovery compatibility candidate

Run 47960454587 reproduced an optimized-only INITIALIZE NullPointerException in zzayd.<init> -> zzayk.create -> Generation.getClient. The existing broad GenAI rules did not fix it. A similar ML Kit issue (https://github.com/googlesamples/mlkit/issues/1018) documents missing Firebase ComponentRegistrar consumer rules and a narrow workaround. Add those registrar rules only, keep R8 and the real APK runtime gate enabled, and inspect the original SDK constructor bytecode and resolved component versions. This is a testable hypothesis, not a confirmed root cause until the exact build passes; no physical-device inference claim.
