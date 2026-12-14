// Candidate only, include at databases/{database}/documents scope.
// Depends on firebase-spark-native-erasure-intake.rules.inc and complete
// writer fences. No create/update, collection list, or peer payload read.
function nativeCanonicalLeafProof(uid) {
  let key = nativeErasureKey(uid);
  return get(/databases/$(database)/documents/accountErasureCanonicalLeavesProofs/$(key)).data;
}
function nativeCanonicalLeafAuthorized(uid) {
  let key = nativeErasureKey(uid);
  let job = get(/databases/$(database)/documents/communityAccountErasureOperations/$(key)).data;
  let proof = nativeCanonicalLeafProof(uid);
  return nativeErasureFreshOwner() && request.auth.uid == uid
    && job.schema == 1 && job.uid == uid && job.state == 'requested'
    && nativeErasureFenceMatches(key, uid, job.createdAtMs)
    && get(nativeErasureGenerationPath(uid)).data.createdAtMs == job.createdAtMs
    && proof.schema == 1 && proof.ownerUid == uid && proof.operation == key
    && proof.createdAtMs == job.createdAtMs && proof.state == 'closed_canonical_no_descendants'
    && proof.boardSlots is list && proof.boardSlots.size() <= 10
    && proof.socialPaths is list && proof.socialPaths.size() <= 8;
}
match /accountErasureCanonicalLeavesProofs/{key} {
  allow get: if nativeErasureOwnKey(key)
    && nativeCanonicalLeafAuthorized(request.auth.uid);
  allow list, write: if false;
}
match /expertPresetEntitlements/{uid} {
  allow get: if nativeCanonicalLeafAuthorized(uid);
  allow delete: if nativeCanonicalLeafAuthorized(uid)
    && resource.data.keys().hasOnly(['enabled', 'slot'])
    && resource.data.enabled is bool && resource.data.slot.matches('^b(0[1-9]|10)$');
}
match /expertPresetBoard/{slot} {
  allow get, delete: if request.auth != null && slot.matches('^b(0[1-9]|10)$')
    && nativeCanonicalLeafAuthorized(request.auth.uid)
    && slot in nativeCanonicalLeafProof(request.auth.uid).boardSlots
    && (request.method == 'get' && resource == null || resource.data.ownerUid == request.auth.uid);
}
match /expertRecipeRequests/{uid}/slots/{slot} {
  allow get: if slot.matches('^([1-9]|10)$') && nativeCanonicalLeafAuthorized(uid)
    && (resource == null || resource.data.ownerUid == uid);
  allow delete: if slot.matches('^([1-9]|10)$') && nativeCanonicalLeafAuthorized(uid)
    && resource.data.ownerUid == uid
    && resource.data.keys().hasOnly(['ownerUid','createdAt','recipe']);
}
match /profiles/{uid}/blocks/{target} {
  allow get, delete: if target.matches('^[A-Za-z0-9_-]{1,128}$')
    && nativeCanonicalLeafAuthorized(uid)
    && ('profiles/' + uid + '/blocks/' + target) in nativeCanonicalLeafProof(uid).socialPaths;
}
match /designs/{design}/{kind}/{uid} {
  allow get, delete: if design.matches('^[A-Za-z0-9_-]{1,128}_([1-9]|10)$')
    && kind in ['stars','reactions','reports','comments']
    && nativeCanonicalLeafAuthorized(uid)
    && ('designs/' + design + '/' + kind + '/' + uid) in nativeCanonicalLeafProof(uid).socialPaths;
}
