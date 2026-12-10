# Pointify optional pixel-art model (private experiment)

This alternative leaves the regular bundled Expert path unchanged unless the
separate Gradle flag is explicitly passed. Existing CI, signing, Stable and
Galaxy Store are unchanged. Nothing is published from this experiment.

- Asset/download source is the [original author's immutable checkpoint](https://huggingface.co/AnticPan/mini-pixel-art/tree/bd954d7888f863e37a6af8846bb523bf6aec214f/m-p1):
  exact 17,670,779-byte ONNX (SHA-256
  `9463bbafc304d173488a736bfc1dac7c407883d8b792a5968fdb40637428e747`).
  The signed APK itself pins that digest, length, repository revision and allowed
  HTTPS origin/one CDN redirect. The runtime accepts no user URLs, credentials,
  unsigned alternate metadata, executable downloads or automatic connections.
- The model is **data only**. No user text, output, account data, or fingerprint
  is sent by Pointify's downloader. After explicit **Download model**, bytes go
  immediately into an app-private temporary file, bounded and checked. Cancellation,
  checksum mismatch, timeout, HTTP errors or missing space leave no installed model.
  A verified file is synced then atomically promoted inside the same no-backup
  directory. Generation, GIF and PNG remain offline. Arm64 only for this draft;
  non-Arm64 behavior stays unchanged.
- APK contains only vocabulary, palette, exact MIT author notice/license, and the
  compact API 29/ARM64 JNI runtime. It does not contain ORT, downloaded weights
  or native sidecars. NDK build verifies expected data and compiles code at build
  time; native code is never fetched by the app.
- Fixed architecture kernels are in `app/src/spritePack/c`; offsets refer only
  to the exact SHA-pinned ONNX bytes. The narrow model does not run arbitrary
  graphs, preprocessors, operators, URLs, or APK code. A new checkpoint
  requires an APK source revision and new independent acceptance.
- Real output: 12/12 fixed red dragon, yellow pencil, hollow green ring and
  penguin samples exactly matched the original FP32 ONNX for every RGBA pixel
  (0/1/224 seed), using the x86 host kernel. On the host, about 5.5–5.9 s per
  16-step image; Python whole-process peak 46,080 KiB including the reference
  harness and model. Actual tablet timing, thermal behavior and cursor apply
  remain unverified. No claim of open-ended English/text-to-image.
- The exact author licenses and notices are kept, and downstream model/training
  rights and planned download route must be approved before public distribution.
  This private proof used previously staged bytes from the exact author snapshot;
  it did not deploy or publish anything.

## Reproduce source build

```sh
bash prototypes/expert-repro/stage-downloadable-sprite.sh "$ANDROID_NDK" \
  /absolute/already-verified/assets /absolute/new-private-stage
gradle --offline :app:assembleDebug :app:testDebugUnitTest \
  -PpointifyDownloadableSpritePath=/absolute/new-private-stage \
  -PpointifyEmbeddedSpriteLocalLab=true
```

The ordinary unprivileged Preview build can pass the same staging flag with
`-PpointifyPreview=true` (without the isolated lab flag). Do not use the
`--embedded-sprite` verifier for this experiment: use `--downloadable-sprite`,
which requires no model in the APK, exact vocabulary/palette/notices, only the
small ARM64 runtime, old size gate and the 7.5 MB hard cap. Existing official
Preview gates still must run unmodified when the owner clears this source. No passing optimized size claim
can be made from only the native component or debug artifact.
