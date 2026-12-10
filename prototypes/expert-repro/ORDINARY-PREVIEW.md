# Ordinary PR #95 Preview with optional Expert runtime

The unprivileged `validate / checks` job stages Expert only for the repository's own
PR #95. It builds from the exact pinned sources and keeps the existing suffix,
version/run-number rules, R8 build, candidate artifact, four Android emulator jobs,
and protected signing/publisher unchanged. The candidate package remains
`com.alroy.pointify.preview`; it is not the private `.preview.expertlab` app.
No production signing variables or live Community configuration are permitted in
the Expert build. This source change does not publish anything by itself.

- For x86/x86_64, the ordinary app libraries stay packaged and Expert remains
  unavailable. On ARM64, the optional native engine loads when compatible.
  Model files are not in the APK and are not downloaded automatically.
- An Expert-generated pulse is previewed first. The explicit system GIF trial is
  guarded by the same exact known firmware, foreground state and existing service
  used by the imported-GIF trial. UI tests do not prove physical playback.
- Only the two ORT ARM64 libraries and Java classes from the checksum-verified AAR
  are staged. The exact JNI names are kept for R8 along with the
  [upstream ONNX Runtime rules](https://onnxruntime.ai/docs/build/android.html#note-proguard-rules-for-r8-minimization-android-app-builds-to-work).
- The Preview with Expert compresses native entries; Android extracts shared
  libraries and their ELF segments still must be 16 KiB-aligned. This follows the
  [Android packaging compatibility guidance](https://developer.android.com/guide/practices/page-sizes).
  The existing comparison is still against the same ordinary debug APK. Do not
  change the comparison or inflate the debug baseline if this candidate is too large.
- The build stages upstream notices for ONNX Runtime Android, stable-diffusion.cpp
  and pinned bundled dependencies. Model weights and their licenses are separate
  from the shipped runtime. The release notice/provenance review, the actual
  optimized APK size and the real ARM64 model/cursor tests are separate gates.

The build is not an implementation of live Firebase activation. It intentionally
excludes app config, secrets and user data. Standalone defaults, Stable and Galaxy
Store builds do not mount this runtime.
