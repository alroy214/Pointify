# Enabler release gates (#46)

Status: **NO-GO for release or general physical activation.** This is a reviewable checklist, not a signed or published build. Main remains root-free; companion owns privileged integration. No production credentials requested, copied or modified.

## Evidence at baseline
- AOSP native cursor backend smoke: API29–37 (9/9) in disposable x86_64 userdebug emulators; intermediate run 47964473170.
- Representative integrated debug builds: API29/33 run 47966469224 and API37 run 47963312408, matching debug signer, apply/restore, unauthorized provider request rejected, stable system_server and SELinux Enforcing. Visual integration evidence inspected in #27.
- SM-G973F Android12 API31 One UI4.1: owner confirmed Pointify 0.2.17 native Samsung route, physical preflight output LEGACY_SIGNATURE_MATCH=true; no physical hook evidence. Isolated S10 cursor lab build run 47971094961 queued at time of review.
- Source baseline eb376bba. Host ABI tested at 050a6dce. #42 has since merged at 34c91880 after all seven CI jobs passed (47999896800); it is not a signed release artifact. #44 and #45 are separate implementation branches, not integrated evidence.

## Signing and package boundaries
Current provider/endpoint trust is exact host package com.alroy.pointify, a single-package calling UID, PackageManager UID match and same signer as companion. Keep these checks at both rendezvous and command endpoint. No broad UID allowlist, shell exception, arbitrary privileged commands, or direct public cursor endpoint. Debug builds in integration use the same runner-generated debug key; this is not evidence of production interoperability.
- [ ] Choose and approve companion signing model with the owner before signing. Existing same-signer trust requires compatible release signer for both packages. If separate signing is needed, design a narrowly pinned host certificate identity with deliberate rotation policy, not a relaxed signature check.
- [ ] Verify intended real release host and companion certificate fingerprints using apksigner verify --verbose --print-certs; record public fingerprints only. Verify install/update path on disposable environment. Never export private signing keys to this repo, chat or CI logs.
- [ ] Wrong signer, wrong package, shared UID, shell caller, unsupported protocol, oversized/malformed payload and trailing data rejection. Same signer alone must not grant access to another package.
- [ ] Decide explicit preview compatibility separately. com.alroy.pointify.preview is NOT the current scoped/authorized package. No automatic wildcard or preview trust expansion. Do not reuse production key merely to make a debug build pass.

## Release host ABI (source-reviewed, not R8 verified)
The pinned host source at 050a6dce has minSdk29, targetSdk37 and release minification enabled. Its narrow keep rules retain EnablerStatus.isActive/isSupported, SamsungEngine methods and EngineResult.Submitted.INSTANCE. The companion currently compiles/targets 36 and minSdk29. Main source after #42 retains the narrow ABI in app/proguard-rules.pro; actual release DEX is still unverified.
- [ ] Verify post-R8 class/method/field names and signatures (including SamsungEngine.getAvailable(), apply(PointerIcon), restore(), both status methods and Submitted.INSTANCE), using mapping and APK inspection without publishing secrets.
- [ ] Test signed minified host + companion end-to-end, not debug host substitution. Verify release still defaults to Samsung native when available; host status defaults false without companion.
- [ ] Review target SDK changes, package visibility, provider exposure and Xposed metadata (API102, system + exact host scope). Review permission inventory; no network/root permission in the main app for this feature.

## Lifecycle and physical validation
- [ ] Complete #44 reconnect/fail-closed behavior, provider/Binder failure injection, UI-thread IPC latency/ANR, restoration and removal; distinguish queued acknowledgement from rendered cursor.
- [ ] Complete #45 truthful setup flow and diagnostics; missing or incompatible runtime cannot appear active.
- [ ] Prepare verified recovery method with owner; physical test only on explicitly approved device. Guard exact firmware for S10 lab, no removal of unrelated modules, no SELinux weakening or persistent framework modifications. S10 native route must remain usable.
- [ ] First physical hook lab: baseline, explicit activation, temporary alternate cursor, native restore, auto-restore behavior, boot/disable/uninstall, system_server PID and Enforcing; use actual mouse and inspect screenshots. Do not conflate native Samsung success with alternate Enabler success.
- [ ] Non-Samsung ARM64 opt-in after S10 evidence and recovery rehearsal; test actual end-to-end host apply/restore, switch apps/windows/displays, preview/cancel, touch, stylus, relative mouse, sleep/wake, reboot and disconnect. Record ROM and framework versions; no claim for untested OEMs.
- [ ] After changes, targeted regression for representative Legacy/Transitional/Modern integrations and Samsung native path; no permanent nine-AVD matrix. No physical changes unless explicitly authorized.

## Packaging and release decision
- [ ] Versioned separate APK, reproducible build commit, SHA256SUMS, installation prerequisites and exact compatibility, dependency versions, opt-in and recovery/disable instructions. State no root required by main itself, but Vector route requires compatible privileged setup. Never promise rootless support based on #41 FRRO experiments.
- [ ] Validate actual release artifact signing and upgrade/downgrade limitations. Publish only after owner approval and evidence. Main release does not bundle Enabler; no auto-install or activation.
- [ ] Record final GO/NO-GO against each item. Missing physical/signing/lifecycle evidence is a release blocker.

No automatic CI or production changes on this branch.

## Offline candidate preflight

The new enabler/tools/release/verify_candidates.py is a read-only Python 3.11+ preflight for an exact non-debuggable host/companion pair. It checks the approved public certificate SHA-256 against both APKs, rejects Preview package identity, checks API29 minimum and the current targets (37/36), reports file digests and checks actual host DEX definitions for all six required method/field descriptors and access flags using SDK dexdump. Run the fixture suite from enabler/tools/release with python -m unittest -v. Example command (SDK build-tools paths supplied by the operator):

    python verify_candidates.py --host Pointify.apk --companion Enabler.apk --cert-sha256 APPROVED_PUBLIC_SHA256 --apksig-jar /path/lib/apksigner.jar --aapt2 /path/aapt2 --dexdump /path/dexdump

This is not a publisher and never reads signing keys. For initial real validation, build the exact integrated host and companion with a disposable shared lab signer only, not production keys; keep lab results separate from production approval. Signer verification uses the SDK ApkVerifier API (same policy as Main), rather than CLI output parsing; a second disposable signer provides a real positive and wrong-pin negative control. Python fixtures cover the remaining parsing/ABI checks but do not establish real tool-output compatibility; actual SDK outputs, runtime negative signed-caller tests and physical recovery remain required. Do not run a second emulator matrix or publish anything solely for this preparation.


Release run 48004464099 verified both pinned signatures and rejected the wrong signer, but failed exact SamsungEngine.restore return descriptor. Leading hypothesis: R8 renamed the EngineResult interface because the keep rule named methods without includedescriptorclasses. Isolated host candidate 91bebd03 adds that narrow modifier, without disabling optimization globally. Next run prints actual mapping and retained DEX method descriptors; the hypothesis and correction are not yet verified. Original main is unchanged. Do not merge until exact signed candidate and normal host checks pass.

Run 48010855036 built all candidates successfully, but failed immediately in the signing step, consistent with the assumed default debug keystore being absent. The next workflow explicitly generates a disposable shared signer and re-signs all five debug/test/release candidates, verifies each against the same pin, generates and verifies separate wrong-signer host/test candidates, deletes temporary keys on exit, and pins merged Main 42440c7a (#51 passed 7/7 and merged). No production signing. Runtime still pending.

Run 48012261526 passed all disposable signing, debug apply/restore, provider restart, setup English/Hebrew and real host dispatch checks. Signed release instrumentation crashed BEFORE the probe body, at AndroidX AppComponentFactoryRegistry.instantiateApplication missing Kotlin Intrinsics. Replace debug AndroidJUnitRunner for the release-only stage with a standalone platform Instrumentation APK (Java, javac/d8/aapt, no Kotlin/AndroidX dependency), signed with the corresponding temporary signer; keep the identical optimized host/companion and same protocol/security assertions. Require explicit per-case PASS and result code -1. Debug instrumentation stays unchanged. No production R8 relaxation. Runtime verification of this harness is pending.

## Production candidate decision (2026-12-08)
Owner explicitly excludes additional physical Pixel/non-Samsung testing as a release gate. S10 v0.3 native apply/restore proven, Pixel hardware compatibility unverified. Initial activation restricted to Google Pixel ARM64 user builds with known APIs and exact runtime ABI checks; existing emulator path retained. Production signing uses the existing main pinned key, same signer for both packages, version-matched separate APKs and SHA256SUMS, no signing identity changes. Publish only after candidate integration and host PR checks pass and the permanent signed pair verifier succeeds. Earlier NO-GO notes above are historical; no final PASS claimed until evidence exists.
