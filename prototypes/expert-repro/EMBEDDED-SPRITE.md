# Single-APK offline Expert pixel-art experiment

This is an isolated source opt-in, not a model publication or a ready-to-sign #95.
It leaves the protected publisher, CI checks, default build, Stable and Galaxy Store
unchanged. Do not confuse the separate debug package with the official #95 Preview.

## What the APK contains

The pinned [AnticPan mini-pixel-art m-p1 model](https://huggingface.co/AnticPan/mini-pixel-art/tree/bd954d7888f863e37a6af8846bb523bf6aec214f)
is a real 16×16 text-to-RGBA pixel-art generator. Its ONNX graph, vocabulary and
palette are APK assets, not user files. No U²-NetP, SD-Turbo, downloader, network
fallback, separate model installation, or user-supplied filename is involved.
The prior manual SD prototype remains a different build mode; flags cannot be combined.

- Exact checkpoint: 17,670,779 B, SHA-256
  `9463bbafc304d173488a736bfc1dac7c407883d8b792a5968fdb40637428e747`.
- Vocab, palette and sampler are fixed. A prompt may use 1–12 recognized English
  tokens. Unsupported words are rejected instead of silently generating an
  unrelated sprite. This is explicitly pixel art, not open-ended visual generation.
- The alpha channel comes directly from generation. A one-pixel transparent margin
  is added without recoloring or cropping the generated pixels. The resulting
  18×18 PNG follows the usual editor/use/apply path. The existing GIF preview can
  turn it into a six-frame pulse; trying the system cursor still requires an
  explicit action and already-supported Samsung firmware. No cloud media write.
- ARM64 uses the two native libraries from the exact ONNX Runtime Android 1.23.2
  AAR. x86/x86_64 app behavior and standard libraries remain; Expert is unavailable
  there. The app stays usable when the optional backend is absent.

## Private staging

Keep the external assets outside the checkout. Given a verified author snapshot and
the pinned Android AAR/license/notice, stage exactly the bytes checked by:

```bash
python3 prototypes/expert-repro/stage-embedded-sprite.py \
  /local/author-snapshot /local/ort-1.23.2.aar /local/ort-LICENSE /local/ort-ThirdPartyNotices \
  /local/new-stage
gradle --offline :app:assembleDebug :app:compileDebugAndroidTestKotlin \
  -PpointifyEmbeddedSpritePath=/local/new-stage -PpointifyEmbeddedSpriteLocalLab=true
```

The local opt-in is debug-only, package `com.alroy.pointify.preview.expertlab`, and
does not enable Community. An ordinary Preview experimental build would use
`-PpointifyPreview=true` with the same staged inputs, without the debug-lab flag.
The ordinary Preview accepts the existing **opt-in Android client-only**
`pointifyPreviewFirebasePath` alongside embedded sprites. Use the existing
`preview-firebase-config.py` to stage the registered Preview project (never admin
credentials). That script permits private backup **only as already configured**;
Expert media publication remains false. Isolated debug lab, Stable, Galaxy Store
and signing jobs cannot opt into this combination.

Validate a privately built ordinary optimized Preview (do not upload it):

```bash
python3 prototypes/expert-repro/preview-package.py verify \
  app/build/outputs/apk/release/app-release.apk \
  /local/exact-unmodified-debug-baseline.apk "$ANDROID_HOME/build-tools/37.0.0" \
  --embedded-sprite --firebase-config /local/staged/pointify-community-preview.json
```

This retains the exact debug-vs-optimized size check, ordinary package identity,
APK signature integrity, 16 KiB native alignment, x86 support, and exact Firebase
client metadata checks. It allows **only** the known model and exact notices and
ORT ARM64 binaries, not the old SD-Turbo JNI library or any additional models.
Normal hosted checks still require all four emulator gates and the protected
publisher; no workflow or signing policy is edited here. Rights review is a
strict precondition before propagating this artifact outside the private build.
No workflow automatically stages the weights or uploads this diagnostic build.

## Quality, size and provenance

On x86_64 CPU with networking disabled, all 12 fixed dragon/pencil/ring/penguin
samples rendered as recognizable pixel art at original and 24px pointer size.
The three rings had 32, 40 and 32 enclosed transparent pixels. The exact Kotlin
sampler matched the independent benchmark after transparent padding and each render
passed a real GIF encode/decode with six 150ms frames and fixed hotspot. Actual ARM64
latency, native cursor use and thermal behavior have not been verified.

The model/vocabulary/palette use about 17.88 MB uncompressed or 16.28 MB on a
representative archive compression test. Reusing only ARM64 ORT and removing the
large SD JNI library makes the existing 36 MB-ish debug cutoff plausible; neither
this calculation nor a standalone debug artifact measures the signed optimized APK.

The author explicitly applies MIT to the exact model weights. The bundled author
NOTICE is kept: the sole training corpus is CC0-labelled [Pixel Art Atlas](https://huggingface.co/datasets/Angais/pixel-art-atlas-1.4m)
and generated with Krea 2. Its CC0 statement does not override the
[Krea license](https://www.krea.ai/krea-2-licensing). The independent random-init
checkpoint contains no upstream weights per the author; downstream output/training
provenance still requires review before redistribution. No licensed claim is made
from the packaging test alone.
