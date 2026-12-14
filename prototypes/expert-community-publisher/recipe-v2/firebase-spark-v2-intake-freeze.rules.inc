// Fresh, closed V2 fixture only: admission and freeze must be one transaction.
// Compose next to firebase-spark-native-erasure-intake.rules.inc, not standalone.
function nativeV2FreezeProofPath(op) {
  return /databases/$(database)/documents/accountErasureV2FreezeProofs/$(op);
}
function nativeV2FreezeOwnerHash(uid) {
  return hashing.sha256(uid).toHexString();
}
function nativeV2FreezeSlotPath(uid, slot) {
  return /databases/$(database)/documents/expertRecipeRequests/$(uid)/slots/$(slot);
}
function nativeV2FreezeJobPath(uid, suffix) {
  let id = nativeV2FreezeOwnerHash(uid) + '-' + suffix;
  return /databases/$(database)/documents/expertV2TrustedJobs/$(id);
}
function nativeV2FreezeValidProof(proof, uid, key, generation) {
  return proof.keys().hasOnly(['schema','uid','createdAtMs','operation','revision','state','slots','jobIds'])
    && proof.schema == 1 && proof.uid == uid && proof.operation == key
    && proof.createdAtMs == generation && proof.state == 'closed_current_v2_only'
    && proof.revision is string && proof.revision.matches('^[a-f0-9]{64}$')
    && proof.slots is list && proof.slots.size() <= 1
    && proof.slots.hasOnly(['1','2','3','4','5','6','7','8','9','10'])
    && proof.jobIds is list && proof.jobIds.size() <= 1
    && (proof.jobIds.size() == 0 || (proof.jobIds[0] is string && proof.jobIds[0].matches('^[a-f0-9]{64}$')));
}
function nativeV2FreezePreservedJob(uid, key, suffix) {
  let path = nativeV2FreezeJobPath(uid, suffix);
  let job = getAfter(path).data;
  return job.owner == nativeV2FreezeOwnerHash(uid)
    && job.status == 'erasing' && job.erasureOperation == key
    && job.erasurePriorStatus in ['queued','claimed','ready','published'];
}
function nativeV2FreezeClosedOnAdmission(data) {
  let uid = data.uid;
  let key = nativeErasureKey(uid);
  let proof = get(nativeV2FreezeProofPath(key)).data;
  return nativeV2FreezeValidProof(proof, uid, key, data.createdAtMs)
    && data.v2FreezeRevision == proof.revision
    && (proof.slots.size() == 0 || !existsAfter(nativeV2FreezeSlotPath(uid, proof.slots[0])))
    && (proof.jobIds.size() == 0
      || !existsAfter(nativeV2FreezeJobPath(uid, proof.jobIds[0]))
      || nativeV2FreezePreservedJob(uid, key, proof.jobIds[0]));
}
function nativeV2FreezeFreshIntakeOwner(uid) {
  let key = nativeErasureKey(uid);
  let path = nativeErasureOperationPath(key);
  let op = getAfter(path).data;
  let proof = get(nativeV2FreezeProofPath(key)).data;
  return nativeErasureFreshOwner() && request.auth.uid == uid
    && !exists(path) && op.schema == 1 && op.uid == uid
    && op.requestedAt == request.time && op.state == 'requested'
    && nativeV2FreezeValidProof(proof, uid, key, op.createdAtMs)
    && op.v2FreezeRevision == proof.revision;
}
match /accountErasureV2FreezeProofs/{key} {
  allow get: if nativeErasureOwnKey(key) && nativeErasureFreshOwner();
  allow list, write: if false;
}
match /expertRecipeRequests/{uid}/slots/{slot} {
  // Exact owner-only canonical get, including an absent slot to detect closure.
  allow get: if request.auth != null && request.auth.uid == uid && nativeErasureFreshOwner()
    && slot in ['1','2','3','4','5','6','7','8','9','10']
    && exists(nativeV2FreezeProofPath(nativeErasureKey(uid)))
    && (resource == null || resource.data.ownerUid == uid);
  allow delete: if nativeV2FreezeFreshIntakeOwner(uid) && resource.data.ownerUid == uid
    && slot in get(nativeV2FreezeProofPath(nativeErasureKey(uid))).data.slots;
}
match /expertV2TrustedJobs/{id} {
  function nativeV2FreezeExactOwnedJob(uid) {
    let prefix = nativeV2FreezeOwnerHash(uid);
    return id.matches('^' + prefix + '-[a-f0-9]{64}$')
      && id.split('-')[1] in get(nativeV2FreezeProofPath(nativeErasureKey(uid))).data.jobIds;
  }
  allow get: if request.auth != null && nativeErasureFreshOwner()
    && nativeV2FreezeExactOwnedJob(request.auth.uid)
    && (resource == null || resource.data.owner == nativeV2FreezeOwnerHash(request.auth.uid));
  allow update: if request.auth != null && nativeV2FreezeFreshIntakeOwner(request.auth.uid)
    && nativeV2FreezeExactOwnedJob(request.auth.uid)
    && resource.data.owner == nativeV2FreezeOwnerHash(request.auth.uid)
    && resource.data.status in ['queued','claimed','ready','published']
    && !('erasurePriorStatus' in resource.data) && !('erasureOperation' in resource.data)
    && request.resource.data.diff(resource.data).affectedKeys().hasOnly(['status','erasureOperation','erasurePriorStatus'])
    && request.resource.data.status == 'erasing'
    && request.resource.data.erasureOperation == nativeErasureKey(request.auth.uid)
    && request.resource.data.erasurePriorStatus == resource.data.status;
}
