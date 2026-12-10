# Private Pointify #95 hosted build proposal

This source-only experiment reproduces the build procedure for the private Expert/GIF
lab without using the original Work session. It is not a release, a device test, a
model downloader, or a route to a published APK. The ordinary #95 workflow is unchanged.

## Next gated action

The workflow is deliberately inert at `prototypes/expert-repro/workflow-example.yml`.
Only after review, create the separate branch `verification/expert-native-repro` from the
exact combined lab source, apply this source patch, and copy that example to
`.github/workflows/expert-native-repro.yml` on that branch. This branch push would trigger
only the new read-only workflow; do not put it on a production branch or edit signing,
releases, existing CI policy, or the public Preview workflow. No such push has been made.

The job verifies the targeted Pointify input subtrees against the local build tree
`3cf3056c2ada82c583acd70f57d725d58f713fa6` (d651 #95 lab plus the Expert/GIF layers).
A normal public checkout containing only the handoff documentation is not the combined
build tree. The proposal is not an instruction to push any bundled objects, vendor the
runtime, or share user/private configuration. The job rejects signing variables and
does not include artifact upload, releases, model downloads, or installation.

## Sources

- [stable-diffusion.cpp](https://github.com/leejet/stable-diffusion.cpp)
  pin `1f843098c1f25f432846aa7e4fc11011b53ff51c`, with its exact GGML gitlink
  `5db9ef67837ac4595b7d1470ef8070bf6c69b0f3`. Downloads only those upstream
  sources; optional model/GUI/web/GPU targets are not built. The two source patches
  split existing tokenizer translation units without changing the headers or functions,
  and add the explicit Android compile header.
- [Android NDK](https://developer.android.com/ndk/downloads/revision_history)
  r28c, package revision `28.2.13676358`, Android 29 minimum and ARM64 CPU.
  The SDK components come from Google's normal SDK Manager, not a private mirror.
- [CMake 3.31.12](https://github.com/Kitware/CMake/releases/tag/v3.31.12),
  [Ninja 1.13.2](https://github.com/ninja-build/ninja/releases/tag/v1.13.2),
  and [ONNX Runtime Android 1.23.2](https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/1.23.2/)
  are pinned and checksum-verified. Runtime/model license review for any distribution is
  separate. No model weights are downloaded, copied, or committed by these scripts.

## Local checks and limits

`build-native.sh check-source CLEAN_PINNED_REPO` checks the patches against the pinned
source without mutating it. `configure-local` and `relink-local` exercise the exact
CMake/link recipes against an already present patched tree, tools and matching archives.

The separate native binary produced by this recipe may have different bytes than the
APK handoff's original native binary. This proposal proves sources, build options, the
ELF contract and the actual packaged input checksum. It does not claim byte-for-byte
reproduction, and does not change the existing handoff's SHA-256 requirements. Build
logs contain sizes and digests only; the job uses ordinary ephemeral runner storage and
does not publish the APK.

Local verification done: clean patch application and all eight vocab pairs byte-verified;
API29/ARM64 native CMake configured; actual shared library linked from matching
prebuilt static archives; ARM64 ELF, two JNI exports, approved Android libraries,
and 16 KiB segment alignment checked. The package verifier accepted the already
assembled isolated Expert lab APK and rejected a wrong probe. The workflow syntax,
shell, and Python parse checks passed. A full clean hosted build, APK build with
Community sources enabled and offline runtime configuration, Android instrumentation,
on-device PNG inference, quality, and the system animated GIF trial are **not** verified
by this proposal. Firebase runtime configuration is intentionally absent.
