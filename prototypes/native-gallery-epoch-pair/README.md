# Native Regular epoch pairing: source review only

Base: advertised Preview 1262 (`3c65adbb5e9ed595b52a3517766ee56c3c5d3cf5`),
not evidence of the installed APK or the currently deployed Firestore Rules.

The unmounted Preview-only constructor option pairs each of three existing
native Regular publish paths and public-changing manual hide/restore with one
blind `FieldValue.increment(1L)` in their existing batch/transaction. It does
not read/create the private epoch, change the existing canonical fields or
dates, or touch Expert, owner-wide hide/restore, or account erasure in app code. The public
constructor, current callers, production, and canonical authority are
unchanged. If later paired Rules or the Admin-created private epoch are absent,
a hypothetical opted-in call must fail atomically, never silently retry
without its paired write.

`fixture.rules` is derived from #441's *synthetic* owner-slot transition
fixture, not an overlay for live Rules. It is not referenced by any app
deployment, Rules deploy config, APK workflow or other pipeline. It models a
verified existing owner only, denies epoch reads/creation/deletion, and allows
a single bounded increment only alongside an actually changed eligible owner
slot with matching action/values/commit timestamp. The fixture deliberately
allows old ordinary canonical writes without an epoch bump. Do not activate
any ready materialized library reader while this is possible. Real enforcement
needs the exact deployed Rules, route inventory, and paired authority for all
publish/hide/restore/erasure sources. Do not deploy this fixture.

`fixture.mjs` is intended only for an isolated local Firestore emulator
and checks both positive and hostile atomic batches. It rejects non-loopback
or real-project execution. Here, JS syntax and static source shape were
checked, not emulator behavior or a compiled Android build.

## Owner-wide and erasure fixture extension

The advertised source has two distinct authorities. `FirebaseVectorAccountVisibility.setHidden`
uses `communityVectorOwnerVisibility` plus the hashed Expert projection and updates up
to ten already-owned slots. `FirebaseSparkOwnerErasureSession.acceptForPreparation`
uses the other vector gate, `communityVectorAccountVisibility`, plus the
Expert gate, new preparing operation and new opaque in-process receipt.
Erasure admission requires fresh reauthentication, not verified email or
ongoing publication permission. The fixture models both shapes and pairs the
same private increment only with the corresponding exact same-commit
before/after evidence. It models one representative owner-wide slot; it does
not prove the composed production Rules can validate ten slot writes plus a
marker, or that its cross-document accesses stay within Firestore budgets.
Run the real updated synthetic tests first, then test the actual reviewed
Rules and their multi-write/per-operation budgets before any paired grant or
strict rollout. This is not a real grant and changes no app caller.
