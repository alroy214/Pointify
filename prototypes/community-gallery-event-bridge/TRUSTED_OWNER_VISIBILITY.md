# Existing primary Preview gateway: explicit Expert hide and restore

Review only. This adds an opt-in POST `/v2/community/expert/jobs/{job}/visibility`
to the existing authenticated primary Preview gateway. It is not an
anonymous request or a separate hosted service. The installed Android direct
Firestore route and current Rules are unchanged. The future client would
send the existing Firebase actor, reviewed digest, expected/current intended
hide flag, explicit confirmation and one retry nonce; never a GitHub secret.

The trusted gateway resolves the author's exact canonical publication from
existing job identity. Before preparing the operation it independently
checks current Preview policy, allowed pilot, owner, both erasure operations
and fences, all owner visibility markers, immutable generation, and current
published source state/version/digest/time. It reads no payload for this
action. Legacy media without an authoritative canonical date fails closed.

A first commit creates the opaque requested receipt and private action
binding, and claims the versioned per-publication lock. This wakes GitHub
while the explicit user-requested mutation is finalized. It also marks a
prior same-authority hide/restore operation superseded. A fresh
transaction rechecks both the lock and unchanged source version before it
updates only canonical `publicationVisibility` via a field mask and marks
the exact operation ready atomically. A repeat of an already applied exact
request returns that applied state; stale requests cannot restore later
hidden data. There is no signed content, UID, or event payload forwarded to
GitHub. No host receives media for this visibility operation.

Primary flag only: `POINTIFY_EXPERT_VISIBILITY_OPERATION_BROKER` defaults off.
Existing Render/backup route remains disabled for this endpoint. The
existing installed Android action is still
`FirebaseExpertPublicationVisibility.setHidden`, whose native Rules allow
only the existing visibility field and no operation receipt. A later
client opt-in must direct only the same verified owner action to this
gateway, and verify a read-back before showing applied. Do not add new
canonical write grants or alternate client fallbacks for this draft.

Account deletion currently uses `FirebaseSparkOwnerErasureSession` and its
generation/fence workflow, not this per-item consent endpoint. No delete
or automatic restore, pre-render publish consent, Rules, secrets, IAM,
billing, enablement, deploy, Android, or cron changes. The latest canonical
recheck/creator GitHub output and asset retirement are still separate.
