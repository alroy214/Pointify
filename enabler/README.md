# Pointify Enabler
Optional standalone Vector module; never a second editor. Main Pointify owns all designs and normal apply/restore operations. Only the companion may intercept those existing operations. Main has read-only installed/supported/active status; no command endpoint or root management.

Milestone B1: separate package, setup screen, Xposed API102 metadata, legacy/modern framework discovery, allowlist and fail-closed development guard. No cursor replacement on physical devices. No IPC, no Settings.Global command, no activation spoofing. API29 is a pending test target; API31/36/37 lab evidence lives in research branch.

B2: authenticated internal cross-process transport with caller signature/UID validation, bounded cursor payload, acknowledgement and default fallback. B3: intercept existing Pointify engine methods only after readiness verification. B4: stress, rollback and emulator integration before physical-device testing. Do not ship this dev APK as a functional enabler.
