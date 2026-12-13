# Durable Expert attribution-to-seal sequence (disposable fixture only)

One currently owner-attributed, canonical Expert V2 publication on the genuine
loopback #159 demo store, with exclusive synthetic writer declaration. Unknown
collection roots, mixed public/job/review/count rows, legacy unbound media,
missing authoritative recipe/receipt or unexpected generation fail closed.
No use of real UID, service, provider, credentials or Auth; no route or mount.

1. Under current EXPERT_PENDING, store a create-only operation/generation
   fingerprint of exact job, review and public-media versions, after the
   same bounded #166/#167 ancestry checks. Replays preserve original sources.
2. The test explicitly advances via the existing #159 ordered progress save
   (no #154 phase reorder). Under EXPERT_PUBLIC, compare the original durable
   checkpoint with a fresh bounded #173 snapshot; a changed version cannot
   silently be repinned. A synthetic trusted pin binds the current public
   preflight to the original pending document version and fingerprint.
   Invoke the existing #178 version-CAS producer. Its scope is exactly
   synthetic owner media, owner count, feed reference and typed receipt.
3. A reconstructed runner under a renewed valid EXPERT_PUBLIC lease sees
   the receipt rather than inferring retirement; #180 independently validates
   sources and creates its durable seal. A further reconstructed runner
   checks that exact seal/receipt and original pin in the same transaction
   as renewed #177 evidence, and creates a distinct private-rehearsal
   eligibility milestone. Conflicting durable records refuse replay;
   matching existing milestone is unchanged.

Original private review, trusted job, original recipe and public receipt
remain intact, including through the final milestone. No private cleanup
method, no VERIFY/AUTH phase advancement or complete-account claim. As the
tests intentionally remain under EXPERT_PUBLIC, fake Auth is untouched. This
does not alter #190/#193's root refusal or establish production eligibility.
A dedicated post-seal cleanup and separately verified absence phase are still
unimplemented. Only this synthetic #184 lineage is extended.

With exact #159 dependencies and Firestore emulator on disposable loopback
`demo-pointify-erasure`, run `python -m unittest -v test_expert_retirement_sequence_emulator`.
