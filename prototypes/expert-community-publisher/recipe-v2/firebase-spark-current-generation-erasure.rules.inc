// Exact native cleanup for the accepted current-generation job/quotas scope.
// Include with the verified native-erasure intake helpers inside Firestore documents.
// The authority closed the full current-generation index before producing this seal.
function nativeCurrentJobProof(key) {
  return get(/databases/$(database)/documents/accountErasureCurrentJobsProofs/$(key)).data;
}

function nativeCurrentJobOwnerKey() {
  return hashing.sha256(request.auth.uid).toHexString();
}

function nativeCurrentJobProofMatches(proof, op, key, uid) {
  return proof.keys().hasOnly(['schema','ownerUid','operation','createdAtMs','state','revision','jobIds','quotaDays'])
    && op.schema == 1 && op.uid == uid && op.state == 'requested'
    && op.createdAtMs is int && op.createdAtMs > 0
    && proof.schema == 1 && proof.ownerUid == uid && proof.operation == key
    && proof.createdAtMs == op.createdAtMs && proof.state == 'closed_current_generation'
    && proof.revision is string && proof.revision.matches('^[a-f0-9]{64}$')
    && proof.jobIds is list && proof.jobIds.size() <= 10
    && proof.jobIds.size() == proof.jobIds.toSet().size()
    && proof.quotaDays is list && proof.quotaDays.size() <= 10
    && proof.quotaDays.size() == proof.quotaDays.toSet().size()
    && get(nativeErasureGenerationPath(uid)).data.createdAtMs == op.createdAtMs
    && nativeErasureFenceMatches(key, uid, op.createdAtMs);
}

function nativeCurrentJobScope() {
  let uid = request.auth.uid;
  let key = nativeErasureKey(uid);
  return nativeErasureFreshOwner()
    && nativeCurrentJobProofMatches(nativeCurrentJobProof(key), get(nativeErasureOperationPath(key)).data, key, uid);
}

function nativeCurrentJobListed(id) {
  let jobIds = nativeCurrentJobProof(nativeErasureKey(request.auth.uid)).jobIds;
  return id.matches('^[a-f0-9]{64}-[a-f0-9]{64}$')
    && id.split('-')[0] == nativeCurrentJobOwnerKey()
    && id.split('-')[1] in jobIds;
}

function nativeCurrentQuotaListed(id) {
  let parts = id.split('-');
  let day = parts[0] + '-' + parts[1] + '-' + parts[2];
  let days = nativeCurrentJobProof(nativeErasureKey(request.auth.uid)).quotaDays;
  return id.matches('^[0-9]{4}-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01])-[a-f0-9]{64}$')
    && id == day + '-' + nativeCurrentJobOwnerKey()
    && day in days;
}

function nativeCurrentJobReviewedState(data) {
  return data.owner == nativeCurrentJobOwnerKey()
    && (data.status in ['queued','ready','published']
      || (data.status == 'erasing' && data.erasureOperation == nativeErasureKey(request.auth.uid)
        && data.erasurePriorStatus in ['queued','claimed','ready','published']));
}

function nativeCurrentJobMediaGone(id) {
  let mediaId = hashing.sha256(id).toHexString();
  return !existsAfter(/databases/$(database)/documents/expertV2PublicMedia/$(mediaId));
}

function nativeCurrentQuotaShape(data) {
  return data.keys().hasOnly(['requests']) && data.requests is int && data.requests >= 0;
}

match /accountErasureCurrentJobsProofs/{key} {
  allow get: if nativeErasureOwnKey(key) && nativeCurrentJobScope();
  allow list, write: if false;
}

match /expertV2TrustedJobs/{id} {
  allow get: if request.auth != null && nativeCurrentJobScope() && nativeCurrentJobListed(id)
    && (resource == null || nativeCurrentJobReviewedState(resource.data));
  allow delete: if request.auth != null && nativeCurrentJobScope() && nativeCurrentJobListed(id)
    && nativeCurrentJobReviewedState(resource.data) && nativeCurrentJobMediaGone(id)
    && !existsAfter(/databases/$(database)/documents/expertV2PrivateReviews/$(id));
  allow list, create, update: if false;
}

match /expertV2PrivateReviews/{id} {
  allow get: if request.auth != null && nativeCurrentJobScope() && nativeCurrentJobListed(id)
    && (resource == null || resource.data.ownerUid == request.auth.uid);
  allow delete: if request.auth != null && nativeCurrentJobScope() && nativeCurrentJobListed(id)
    && resource.data.ownerUid == request.auth.uid && nativeCurrentJobMediaGone(id);
  allow list, create, update: if false;
}

match /expertV2QuotaAccount/{id} {
  allow get: if request.auth != null && nativeCurrentJobScope() && nativeCurrentQuotaListed(id)
    && (resource == null || nativeCurrentQuotaShape(resource.data));
  allow delete: if request.auth != null && nativeCurrentJobScope() && nativeCurrentQuotaListed(id)
    && nativeCurrentQuotaShape(resource.data);
  allow list, create, update: if false;
}

// No write/read access added for expertV2QuotaCommunity, other owners, or the
// publication count. That derived count needs independent full-media absence.
