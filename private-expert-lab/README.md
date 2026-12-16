# Private Pointify Expert lab

This local build input is not a release, download source, or an install action. Do not
commit or distribute the model weights, native binary, or AAR. The optional Gradle
property selects this source set for a debug-only package with the isolated ID
`com.alroy.pointify.preview.expertlab`. It cannot build a signed release or mount live
Community. The otherwise identical ordinary build contains no native Expert runtime.

Local build inputs (not in the patch):

- `jniLibs/arm64-v8a/libpointify_expert_probe.so`: SHA-256
  `9619024026466c565b1e485c5c5d48adc9582075d85783b83017de6cfcfa3f90`,
  API-29 ARM64 JNI private build based on stable-diffusion.cpp
  `1f843098c1f25f432846aa7e4fc11011b53ff51c` with the existing build fixes (MIT).
- `dependencies/onnxruntime-android.aar`: ONNX Runtime Android 1.23.2, SHA-256
  `82048d1f462218adae4ba76477089ab0ba76093d84f733540066db1a8ba6b827`.
  See [upstream ONNX Runtime license](https://github.com/microsoft/onnxruntime/blob/v1.23.2/LICENSE)
  and its third-party notices. The host JAR notice is not a substitute for Android-specific
  notice review before distribution.

Expert setup prompts for two local documents and verifies exact lengths/SHA-256 in app-private
staging. Models are never packaged; no model fetch URL is used by Pointify.
The system document picker requests local-only content. The files require about 1.9 GB free
device storage in addition to the user-held source files:

- [SD‑Turbo Q4 converter card](https://huggingface.co/samoudi/sd-turbo-gguf):
  `sd_turbo_q4_0.gguf`, 1,847,909,248 bytes,
  `d069ef2b2d3d5c2465662d706c242a1016db56163c109bd7e3008a94cdd00359`.
  [Stability Community License](https://huggingface.co/stabilityai/sd-turbo/blob/main/LICENSE.md)
  applies; do not infer distribution or commercialization approval from this lab.
- `u2netp.onnx`, 4,574,861 bytes,
  `309c8469258dda742793dce0ebea8e6dd393174f89934733ecc8b14c76f4ddd8`.
  Review the exact ONNX conversion and weight lineage independently of the
  [U‑2‑Net source repository license](https://github.com/xuebinqin/U-2-Net/blob/master/LICENSE)
  before redistribution.

Proposed physical acceptance (not performed): on ARM64 Samsung tablet, open Customize >
AI Designer > Expert; pick files separately, import, then use airplane mode to request a
dragon. Review silhouette, alpha and contrast at actual cursor size before selecting Use.
Apply is a separate on-device action. Repeat for hollow ring, cancellation and DeX; record
latency, peak memory and whether the real cursor renders. Reject failed/squashed masks,
do not claim generation just because the APK launches. The existing separate
"Experimental: Apply GIF" entry stays guarded by same adaptive-service support checks and
imports a user GIF; it does not claim the model generates GIFs.
