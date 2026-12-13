# Synthetic Expert Public retirement seal

Only the exact loopback Firestore adapter and #159 demo operation store may
write this proposed demo seal for a generated synthetic fixture identity.
Not a production schema, route, writer-attestation system or cleanup step.

In one transaction, run the same #177 retirement observation before writing
anything: current Expert Public lease and original generation, independently
pinned #173 snapshot/successor and exact owner ancestry, original job/review
versions, and absent owner public/count/feed references. Check #178's
separately stored synthetic pin in that transaction, then create a single
seal under the same operation with an exists-false precondition. The seal
contains schema, operation/generation, the three digests, and the exact
provider updateTime of the retired public receipt that was observed. It
does not store raw UIDs, receipt payloads, or neighboring records.

A matching seal is idempotent after revalidating its sources under a current
lease and unchanged generation, including after lease renewal. Expired lease,
unverified/missing/rewritten attribution, incorrect pin, and an existing seal
with different fields cannot alter the seal or its underlying records. The
original job, review, receipt, feed and media observations are untouched.

Stop at this handoff. No cleanup order is changed and there is no Phase VERIFY
reader yet. Retention, trusted production authority, global writer drainage,
and an independently verified absence inventory remain unresolved. The future
handoff reader must independently establish which seal it expects before
allowing any later removal. Never infer real-account erasure from a demo seal.

With exact #159 on PYTHONPATH and the disposable emulator from #178:
`python -m unittest -v test_expert_retirement_seal_emulator test_expert_retirement_receipt_emulator`.
