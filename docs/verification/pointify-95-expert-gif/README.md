# Pointify #95 Expert and GIF tablet build

This local debug candidate was prepared for the tablet validation tracked in [Pointify PR #95](https://github.com/alroy214/Pointify/pull/95).

## APK

| Field | Value |
| --- | --- |
| File | [Pointify-95-Expert-GIF-arm64-debug.apk](https://media.githubusercontent.com/media/alroy214/Pointify/handoff/pointify-95-expert-gif-tablet-build/docs/verification/pointify-95-expert-gif/Pointify-95-Expert-GIF-arm64-debug.apk) |
| Application ID | `com.alroy.pointify.preview.expertlab` |
| Version | `0.2.0-expertlab`, versionCode `2` |
| Platform | ARM64 debug, minSdk `29`, targetSdk `37` |
| Size | 107,796,955 bytes |
| SHA-256 | `f3ab5374cd6997611048b32e9c54b459141f2227e2b15039302ea391f0adcbb6` |
| Signer | Single `CN=Android Debug` certificate, APK Signature Scheme v2 |
| Signer certificate SHA-256 | `9df475ec004c4bd23c26e82b5caac6e48744fe329955f889620436d5134a5d07` |

## Reproduction

Use the owner repository at base commit [`d651f91de6f3c89288a0f74d91e2b22018e036f8`](https://github.com/alroy214/Pointify/commit/d651f91de6f3c89288a0f74d91e2b22018e036f8) from `verification/tablet-lab-95`. The expected base tree is `8178ac937e7f0a801cd4eefc411fe0db5dfa00bb`. The kit runner creates a detached worktree, verifies the inputs, applies the three patches in the listed order, and checks the resulting Git tree `3cf3056c2ada82c583acd70f57d725d58f713fa6`. The build used the kit's patches byte for byte. There were no additional application source edits.

Use Windows, Python 3.13.5, Zulu OpenJDK 17.0.8, Gradle 9.3.1, AGP 9.1.1, Kotlin and Compose compiler plugin 2.4.21, Android SDK Platform API 37.0 revision 2, and Android Build Tools 37.0.0. Set `JAVA_HOME` to the JDK and the two Android variables to the SDK. Use a shell free of `POINTIFY_*` deployment or signing variables. Run from the extracted build kit and pass a fresh worktree path.

```powershell
$env:ANDROID_HOME = '<Android SDK>'
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$env:GRADLE_OPTS = '-Dorg.gradle.project.android.builder.sdkDownload=false'
python .\build-pointify95.py --repo '<Pointify checkout>' --worktree '<fresh worktree>' --native .\native\libpointify_expert_probe.so --ort '<verified AAR>' --gradle '<Gradle 9.3.1>\bin\gradle.bat'
```

The runner executed the following Gradle command from the patched worktree. Here `$gradle` is the absolute path to `gradle.bat` and `$lab` is the absolute path to the worktree's `private-expert-lab` directory.

```powershell
& $gradle --no-daemon --max-workers=2 '-PpointifyPreview=true' '-PpointifyCommunityOnline=false' "-PpointifyPrivateExpertLabPath=$lab" ':app:assembleDebug' ':app:testDebugUnitTest' ':app:compileDebugAndroidTestKotlin'
```

- **Preview and accounts:** Built with `pointifyPreview=true`. This includes the Community feature, Firebase adapter, and account and backup code and libraries. `pointifyCommunityOnline=false` leaves the configuration asset out of the APK. The inspected APK contains neither the configuration asset nor `FirebaseInitProvider`. The configuration loader disables online Community and account backup in this build.
- **Expert:** The runner mounts the kit's Expert Kotlin sources and resources into the debug variant and stages the kit-supplied `libpointify_expert_probe.so` in `private-expert-lab/jniLibs/arm64-v8a/`. The kit identifies the prebuilt JNI library as based on stable-diffusion.cpp `1f843098c1f25f432846aa7e4fc11011b53ff51c`, Android NDK r28c and API 29. The Windows build consumed the prebuilt library. Gradle adds the staged ONNX Runtime AAR and packages `libonnxruntime.so` and `libonnxruntime4j_jni.so` for ARM64 alongside the JNI bridge. The APK ships without model weights. Testing Expert generation requires the two local model files identified by the kit.
- **GIF:** The local animated GIF encoder and Expert GIF panel are included. The encoder uses the selected raster.
- **Signing:** The original build used the host's Android debug signing configuration. A different host debug certificate will change the signed APK and its hash.

## Dependencies and checksums

[resolved-dependencies.tsv](resolved-dependencies.tsv) records the selected Maven versions and Gradle's repository names. It covers the debug compile and runtime graphs, JVM test compile and runtime graphs, Android test compile graph, and buildscript classpath. The inventory was collected in a separate offline Gradle invocation against the same patched tree and flags. `Google` is [Google Maven](https://dl.google.com/dl/android/maven2/) and `MavenRepo` is [Maven Central](https://repo.maven.apache.org/maven2/). Gradle Plugin Portal was configured for plugin resolution. The local AAR and native library are listed below.

| Local build input | SHA-256 | Source or role |
| --- | --- | --- |
| `build-pointify95.py` | `aa043772b75a0a94057b37e47e71d67f7333613434a376c76b3fc9713fa262cb` | Build kit runner |
| `Pointify-95-Private-Expert-GIF-Lab.patch` | `d639d46b37e94e9e53fd23d75f84c292d1f89eb1dd147cad29fcf332ed848bd5` | Build kit patch 1, Expert debug variant and bridge integration |
| `Pointify-64-Local-Animated-GIF.patch` | `1aa5650740c839a66797358e6518dfa455f068d5eae0fb1b7605df3e92a654f5` | Build kit patch 2, local GIF encoder and JVM tests |
| `Pointify-64-Private-Expert-Animation-Trial.patch` | `bd593f4b52068726ef0b886895578dc1e0edd681dbc9545420f940f4626a133c` | Build kit patch 3, Expert GIF UI and instrumentation tests |
| `libpointify_expert_probe.so` | `9619024026466c565b1e485c5c5d48adc9582075d85783b83017de6cfcfa3f90` | Prebuilt ARM64 bridge from the build kit |
| `onnxruntime-android-1.23.2.aar` | `82048d1f462218adae4ba76477089ab0ba76093d84f733540066db1a8ba6b827` | [Maven Central](https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/1.23.2/onnxruntime-android-1.23.2.aar) |
| `gradle-9.3.1-bin.zip` | `b266d5ff6b90eada6dc3b20cb090e3731302e553a27c5d3e4df1f0d76beaff06` | [Official Gradle distribution checksum](https://services.gradle.org/distributions/gradle-9.3.1-bin.zip.sha256) |
| `platforms/android-37.0/android.jar` | `bf1b4387cc7ca94fc6ef684f040d9d16fbf16248e181819f020736ea2053f177` | Official Android SDK Platform |
| `platforms/android-37.0/core-for-system-modules.jar` | `b8f6e4cfad9219fe614f81623534e858eeb3aea3e08eefc47ced42b69bfad035` | Official Android SDK Platform |

## Actual results

| Step | Result |
| --- | --- |
| `:app:assembleDebug` | Passed. Created the APK above. |
| `:app:testDebugUnitTest` | Passed. 87 tests across 28 suites, with 0 failures, 0 errors, and 0 skipped. Four GIF tests covered looping, raster transparency and hotspot preservation, export bounds and determinism, and invalid inputs. |
| `:app:compileDebugAndroidTestKotlin` | Passed. Compiled the instrumentation sources, including the Expert raster and GIF panel tests. |
| APK inspection | Passed. Verified the package, version, debug flag, ARM64 libraries, and absence of Firebase configuration and `FirebaseInitProvider`. |
| `apksigner verify --verbose --print-certs` | Passed. Verified one Android Debug v2 signer. |
| `zipalign -c -P 16 4` | Passed. |
| Device execution | No install was performed. Instrumentation, physical tablet behavior, DeX, inference, and live account backup remain untested. |

All three requested Gradle tasks succeeded. Gradle warned that it packaged the native libraries unchanged because it could not strip them. It also reported deprecations. These warnings did not stop the build.

The handoff branch's pinned `ktlint` and `detekt` checks passed locally on JDK 21. The handoff commit uses `[skip ci]` to avoid triggering the separate automatic Preview publisher. The PR delivers the local debug APK and its verification record.
