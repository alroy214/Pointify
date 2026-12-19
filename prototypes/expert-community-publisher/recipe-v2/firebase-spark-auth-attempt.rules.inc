// Include with native erasure intake. Client state never asserts Auth disappearance.
function nativeAuthReservationValid(key, data) {
  let op = get(nativeErasureOperationPath(key)).data;
  let prog = get(/databases/$(database)/documents/communityAccountErasureOwnerProgress/$(key)).data;
  return data.keys().hasOnly(['schema', 'uid', 'createdAtMs', 'clientReceipt', 'phase', 'updatedAt'])
    && data.schema == 1 && data.uid == request.auth.uid
    && data.createdAtMs is int && data.createdAtMs > 0
    && op.state == 'requested' && op.uid == data.uid && op.createdAtMs == data.createdAtMs
    && nativeErasureOpaqueReceipt(op.v2FreezeRevision) && op.clientReceipt == data.clientReceipt
    && nativeErasureOpaqueReceipt(data.clientReceipt)
    && get(nativeErasureGenerationPath(data.uid)).data.createdAtMs == data.createdAtMs
    && nativeErasureFenceMatches(key, data.uid, data.createdAtMs)
    && get(nativeErasureFencePath(key)).data.writerFenceContract == 'pointify-native-erasure-all-writers-v1'
    && prog.ordinal == 7 && prog.revision == 7 && prog.uid == data.uid
    && prog.createdAtMs == data.createdAtMs && prog.clientReceipt == data.clientReceipt
    && !exists(/databases/$(database)/documents/pointifyPrivateBackups/$(data.uid)/snapshots/named)
    && data.updatedAt == request.time;
}

match /communityAccountErasureAuthAttempts/{key} {
  allow get: if nativeErasureOwnKey(key);
  allow create: if nativeErasureOwnKey(key) && request.auth.token.email_verified == true
    && nativeAuthReservationValid(key, request.resource.data)
    && request.resource.data.phase == 'attempt_recorded';
  allow update: if nativeErasureOwnKey(key) && request.auth.token.email_verified == true
    && nativeAuthReservationValid(key, request.resource.data)
    && resource.data.phase == 'attempt_recorded'
    && request.resource.data.phase == 'needs_fresh_confirmation'
    && request.resource.data.diff(resource.data).affectedKeys().hasOnly(['phase', 'updatedAt']);
  allow list, delete: if false;
}
