// Candidate only. Compose with the exact live rules and existing deletion
// fence; this is NOT a deployable standalone ruleset.
// Proof fields must come from an authoritative closed owner/alias/descendant census
// after ordinary profile, handle, and descendant writers are fenced.
// No minting or updating the proof is authorized to any client.
match /accountErasureProfileProofs/{operation} {
  allow get: if request.auth != null && request.auth.token.email_verified == true
    && resource.data.ownerUid == request.auth.uid
    && resource.data.operation == operation
    && resource.data.schema == 1
    && sparkProfileCleanupOperation(request.auth.uid) == operation;
  allow list, write: if false;
}
function sparkProfileCleanupOperation(uid) {
  return hashing.sha256('pointify-preview-erasure:' + uid).toHexString();
}
function sparkProfileCleanupProof(uid) {
  return get(/databases/$(database)/documents/accountErasureProfileProofs/$(sparkProfileCleanupOperation(uid))).data;
}
// An existing owner-private reads/fence integration must ensure the exact
// profile and claimed handle are readable after deletion for independent
// absence proof. Do not allow arbitrary handle lookups through this function.
function sparkProfileCleanupMayDelete(uid, handle) {
  let key = sparkProfileCleanupOperation(uid);
  let proof = sparkProfileCleanupProof(uid);
  let job = get(/databases/$(database)/documents/communityAccountErasureOperations/$(key)).data;
  let vector = get(/databases/$(database)/documents/communityVectorAccountVisibility/$(uid)).data;
  let expertKey = hashing.sha256(uid).toHexString();
  let expert = get(/databases/$(database)/documents/communityAccountVisibility/$(expertKey)).data;
  return request.auth != null && request.auth.uid == uid
    && request.auth.token.email_verified == true
    && request.auth.token.auth_time is int
    && timestamp.value(request.auth.token.auth_time * 1000) <= request.time
    && timestamp.value(request.auth.token.auth_time * 1000) >= request.time - duration.value(5, 'm')
    && vector.state == 'erasing' && vector.operation == key
    && expert.state == 'erasing' && expert.operation == key
    && job.state == 'active' && job.uid == uid && job.phase == 'profile_handles'
    && proof.schema == 1 && proof.operation == key && proof.ownerUid == uid
    && proof.createdAtMs == job.createdAtMs
    && proof.handle == handle && proof.state == 'canonical_only_no_descendants'
    && get(/databases/$(database)/documents/handles/$(handle)).data.uid == uid
    && get(/databases/$(database)/documents/profiles/$(uid)).data.handle == handle
    && get(/databases/$(database)/documents/profiles/$(uid)).data.displayName == handle
    && !existsAfter(/databases/$(database)/documents/handles/$(handle))
    && !existsAfter(/databases/$(database)/documents/profiles/$(uid));
}
