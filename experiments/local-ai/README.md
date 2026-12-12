# Pointify Local AI — downloadable model pack POC

## Isolation
Stacked experimental PR based on integration/on-device-designer (PR #54). Keep all experiments under experiments/local-ai. Do not change app production sources, Enabler, Firebase, signing, or regular build dependencies. Do not merge before owner approval. When #54 merges, retarget/rebase the experiment on main and verify the diff excludes the parent feature. No APK build merely for this planning document.

## Phase 1: desktop feasibility
- Pin llama.cpp revision, reproducible CPU-only build, official upstream model provenance, license, exact GGUF artifact URL, size and SHA-256 before downloading.
- Try Gemma 3 270M instruction-tuned Q4 first, then Q8 if needed, then Qwen2.5 0.5B Instruct Q4 if needed. Model size estimates are not acceptance evidence. Check license and distribution obligations separately.
- Use the actual Pointify DesignerCandidateParser contract; use GBNF/JSON grammar for structural constraints and keep semantic validation independent.
- Run 30 representative prompts covering shape, colors, size, contrast, style and ambiguous/invalid requests; record raw output, parse outcome, semantic rubric, generation latency and failure details. Do not count syntactically valid output as prompt adherence automatically.
- Separate expert track: reuse the bounded V1 custom-vector experiment as a feasibility candidate; prove real model-generated novel geometry, render it and inspect transparent pixels/hotspot. No claim of native bitmap generation or production integration.
- Stop or change model if quality is inadequate. No Android build before useful desktop evidence.

## Phase 2: isolated Android runtime
- ARM64 CPU-only JNI prototype; pin compiler/runtime revision, measure compressed APK delta, installed native library bytes, peak process memory, cold/warm latency and cancellation. Use Pixel 9 Pro XL and SM-X840, including root and offline mode. Check unsupported ABI and memory pressure.
- Main APK added-size target <= 1 MB is an integration goal, not a claimed measurement. If embedded native runtime exceeds it, evaluate a separately installed optional engine APK with a bounded authenticated interface, rather than downloading executable libraries. Measure total engine APK separately.
- Reuse DesignerProvider, parser and renderer only after feasibility is established. No AICore availability gate for the independent runtime.

## Phase 3: downloadable data-only model pack
- Explicit consent, display exact download size/license, Wi-Fi preference, storage preflight, cancellable/resumable transfer with validated server range behavior; pin trusted model ID/revision/size/SHA-256.
- App-private storage, temporary file, verify complete length and SHA-256, atomically promote only validated GGUF, preserve last working pack during failed replacement. Reject tampered/truncated/unsupported pack. No arbitrary executable downloads. Allow delete/update and free storage. Avoid backing up model weights.
- No telemetry, cloud inference, or prompt uploads. Download is optional; offline inference after provisioning. Keep existing Gemini Nano route independent and available when supported.

## Proposed acceptance targets (not measured)
- Model <= 500 MB download (decimal MB).
- Main APK incremental size <= 1 MB, measure against exact equivalent baseline build.
- Median generation <= 10 seconds on target physical devices, report cold/warm separately.
- Peak incremental process memory <= 1 GB.
- >= 90% semantic prompt adherence across the predefined corpus; 0 accepted invalid outputs.
- Offline generation after installation; verify repeat, cancellation, model deletion, and recovery after corrupted downloads.
- Expert geometry quality assessed separately; no promise of open-ended image generation.

## Checkpoint
- [ ] Desktop constrained preset generation demonstrated
- [ ] Expert custom vector generation demonstrated or explicitly rejected
- [ ] Android native prototype and measured size/memory/latency
- [ ] Model pack lifecycle and offline validation
- [ ] Owner review and integration decision

No model downloaded, benchmark performed, native runtime integrated or APK built by this initial planning commit.

## Runnable desktop benchmark (implementation, no measured model result yet)

The experiment includes 30 fixed prompts, a constrained GBNF grammar, and a
desktop JVM bridge compiled directly with the production Kotlin parser.
The benchmark uses only local caller-supplied binaries and model files; it
verifies both SHA-256 pins before running, never downloads anything, and writes
raw output, parser decisions, strict field-level semantic scores and cold
process latency to a new JSON report. Grammar compliance alone is not acceptance.
Record the upstream revision/license and hardware separately. Warm latency,
peak RSS and novel expert geometry still need separate measurements.

From repository root (Python 3.11+, JDK 17, Kotlin compiler, pinned llama-cli):

```sh
kotlinc app/src/main/java/com/alroy/pointify/core/PointerDesign.kt \
  app/src/main/java/com/alroy/pointify/core/PointerLimits.kt \
  app/src/main/java/com/alroy/pointify/core/DesignerCandidateParser.kt \
  experiments/local-ai/ParserMain.kt -include-runtime -d /tmp/pointify-parser.jar
python3 experiments/local-ai/benchmark.py --model /path/model.gguf \
  --model-sha256 MODEL_SHA256 --runtime /path/llama-cli \
  --runtime-sha256 RUNTIME_SHA256 --parser-jar /tmp/pointify-parser.jar \
  --output /tmp/pointify-local-ai-report.json
```

Use a llama.cpp revision that supports the listed CLI flags; unsupported flags
are recorded as a runtime failure, not a model pass. The corpus targets explicit
field adherence rather than subjective aesthetic quality. No Android runtime,
model download, benchmark result or distribution approval is implied.
