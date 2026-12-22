# Expert public profile avatar: review-only server slice

The existing Expert V2 gateway has canonical attributed publications, but the public
profile projection does not have a profile-avatar reference. This slice implements
and tests the reusable, transaction-bound eligibility check. It adds no endpoint,
Firestore permission, IAM role, deployment, client option, or profile write.

An eligible asset is one exact Expert V2 PNG already publicly published and attributed
to the authoritative profile owner. An individually hidden, withdrawn, held, removed,
unattributed, digest-mismatched or corrupted asset is not eligible. Account-level
visibility and native erasure are checked in the same transaction. The legacy public
media compatibility exception does not apply. Nothing uploads local image bytes.

## Required integration before enabling the option

1. Implement an opt-in server-owned profile projection carrying only publication ID
   and digest, with clear/replace independent of avatar availability. Give clients no
   direct writes to that projection. The command must verify auth, derive the owner UID,
   require explicit selection, obey Community write policy, and validate the reference
   in the same transaction as the selection write. Add selection to account-erasure
   inventory and prevent stale writes during erasure. A missing reference always falls
   back to the existing ordinary avatar. Never backfill or migrate local choices.
2. On every public avatar read, bind the selected reference to the authoritative profile
   inside the same read snapshot and call the eligibility check; return no stale
   successful image on error, hide, or erasure. Use a non-cacheable response and keep
   legacy vector/doodle/Google profile consumers unchanged until their integration is
   ready. Audit public profiles, gallery creator cards, and older APK behavior.
3. Verify that the production authority and erasure job have the precise new document
   permissions; prove same-account selection, replacement and clearing, rejected
   cross-account/local/stale selections, and immediate hidden/deleted fallback against
   emulators before turning on a client picker. Do not deploy from this draft.
