# Canonical Expert PNG publication receipts (#371)

Opt-in, not deployed. The existing canonical publication gateway can
create an exact immutable order receipt in the transaction that already
checks the verified owner's trusted job, bounded unexpired review, payload
digest, owner visibility and native erasure guard. For a newly successfully
verified PNG, the same UTC publication time is stored in the canonical
document and in `expertV2ImageOrderReceipts/{opaqueId}`. The opaque ID uses
the existing Gallery token domain. The receipt contains only schema and
publication timestamp: no owner key, account identifier, source identifier,
review, metadata beyond order, or media bytes. Create is guarded by
`exists:false`. A repeated canonical publish takes the existing idempotent
path; it does not create or repair a receipt. GIF remains unchanged.

This fragment deliberately grants no read or list access and creates no IAM
role. The Draft Preview mount enables it only on the existing `primary`
mount when explicitly configured. Current source wiring: the Vercel adapter
calls the existing primary Preview mount; the Render adapter calls
`backup` and is expressly not eligible. Both share Python source but this
change does not change Render service behavior or require it for the app's
reads. The actual published deployment route must be verified before
claiming coverage; if the app publishes only through backup today, this
primary-only staged hook does not affect those requests.

A receipt alone does not prove current public visibility. No app/Pages read
route is changed. Preview 1020 still uses the existing bounded legacy
projection; #372 still uses scoped exact documents. Hide, restore, erase,
legacy media backfill, and inventory publication remain separate and must
use the authoritative visibility checks before exposing any projection.
Never expose a blanket query for receipts without a separate review of
those semantics. No service, deploy, data mutation, rules grant, or secret
is part of this draft.
