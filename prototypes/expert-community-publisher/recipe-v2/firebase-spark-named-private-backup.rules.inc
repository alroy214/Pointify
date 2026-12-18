// Staged fragment only. Do not deploy by itself or append duplicate permissive match blocks.
// Compose alongside the named-aware Android worker and compatibility edits in the rollout doc.
function namedPrivateBackupPath(uid) {
  return /databases/$(database)/documents/pointifyPrivateBackups/$(uid)/snapshots/named;
}

function namedPrivateOwner(uid) {
  return owner(uid) && request.auth.token.email_verified == true;
}

function namedPrivateGeneration(uid, generation) {
  return generation is int && generation > 0
    && get(nativeErasureGenerationPath(uid)).data.createdAtMs == generation;
}

function namedPrivateCleanup(uid) {
  let key = nativeErasureKey(uid);
  let op = get(nativeErasureOperationPath(key)).data;
  return namedPrivateOwner(uid) && op.state == 'requested' && op.uid == uid
    && namedPrivateGeneration(uid, op.createdAtMs)
    && nativeErasureFenceMatches(key, uid, op.createdAtMs);
}

function namedPrivatePreparing(uid) {
  let op = get(nativeErasureOperationPath(nativeErasureKey(uid))).data;
  return namedPrivateOwner(uid) && nativeAppDeletionPending(uid)
    && namedPrivateGeneration(uid, op.createdAtMs);
}

function validNamedPrivateBank(uid, data) {
  return exact(data, ['schema','revision','payload','updatedAt','accountCreatedAtMs'])
    && data.schema is int && data.schema == 2
    && data.revision is int && data.revision >= 1
    && data.payload is bytes && data.payload.size() > 0 && data.payload.size() <= 786432
    && data.updatedAt == request.time && namedPrivateGeneration(uid, data.accountCreatedAtMs);
}

function namedPrivateBackupEnabled() {
  return get(/databases/$(database)/documents/config/privateBackup).data.get('namedProfilesEnabled', false) == true;
}

function canReadNamedPrivateBank(uid) {
  return privateBackupOwner(uid) && namedPrivateBackupEnabled()
    && nativeErasureOrdinaryReadAllowed(uid)
    && (!exists(namedPrivateBackupPath(uid)) || namedPrivateGeneration(uid, resource.data.accountCreatedAtMs));
}

function canWriteNamedPrivateBank(uid) {
  return privateBackupOwner(uid) && namedPrivateBackupEnabled()
    && nativeErasureOrdinaryWriteAllowed(uid)
    && validNamedPrivateBank(uid, request.resource.data);
}

match /pointifyPrivateBackups/{uid}/snapshots/named {
  allow get: if canReadNamedPrivateBank(uid) || namedPrivateCleanup(uid) || namedPrivatePreparing(uid);
  allow create: if canWriteNamedPrivateBank(uid) && request.resource.data.revision == 1;
  allow update: if canWriteNamedPrivateBank(uid)
    && request.resource.data.accountCreatedAtMs == resource.data.accountCreatedAtMs
    && request.resource.data.revision == resource.data.revision + 1;
  allow delete: if (namedPrivateCleanup(uid) || namedPrivatePreparing(uid)) && resource.data.schema == 2
    && namedPrivateGeneration(uid, resource.data.accountCreatedAtMs);
  allow list: if false;
}

// Integrate this condition into the existing v1 GET rule, not as a separate allow.
function namedPrivateLegacyProofAllowed(uid) {
  return nativeErasureOrdinaryReadAllowed(uid) || !exists(namedPrivateBackupPath(uid));
}
