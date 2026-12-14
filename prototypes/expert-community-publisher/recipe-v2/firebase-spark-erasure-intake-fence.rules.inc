// Candidate-only. Conjoin these helpers to EVERY existing ordinary
// authenticated account path; adding a separate allow is ineffective (OR).
// Do not use the ordinary-access helpers for the isolated cleanup worker.
// This does not disable Firebase Authentication login or launch a worker.
function sparkErasureOperation(uid) {
  let key = hashing.sha256('pointify-preview-erasure:' + uid).toHexString();
  return /databases/$(database)/documents/communityAccountErasureOperations/$(key);
}
function sparkOrdinaryOwnerRead(uid) {
  return request.auth != null && request.auth.uid == uid
    && !exists(sparkErasureOperation(uid));
}
function sparkOrdinaryOwnerWrite(uid) {
  return request.auth != null && request.auth.uid == uid
    && !existsAfter(sparkErasureOperation(uid));
}
match /communityAccountErasureClientReceipts/{opaque} {
  // Anonymous capability GET survives app sign-out. No UID, job ID, email,
  // timestamp of request, progress phase, failure, or unrelated data allowed.
  allow get: if opaque.matches('^[a-f0-9]{64}$')
    && ((resource.data.keys().hasOnly(['state']) && resource.data.state == 'in_process')
      || (resource.data.keys().hasOnly(['state','expiresAt']) && resource.data.state == 'complete'
        && resource.data.expiresAt is int
        && request.time < timestamp.value(resource.data.expiresAt * 1000)));
  allow list, write: if false;
}
