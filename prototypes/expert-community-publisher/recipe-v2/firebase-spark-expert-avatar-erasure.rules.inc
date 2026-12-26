// Exact owner erasure only. The normal writer is a trusted Preview transaction.
// Preparing permits discovery after fresh paired consent, never deletion.
function sparkAvatarErasureOwner(uid) {
  let job = get(nativeErasureOperationPath(nativeErasureKey(uid))).data;
  return request.auth != null && request.auth.uid == uid
    && job.uid == uid && job.schema == 1 && job.state == 'preparing'
    && job.createdAtMs is int && job.createdAtMs > 0
    && nativeErasureOpaqueReceipt(job.clientReceipt)
    && nativeErasureInProcess(get(nativeErasureReceiptPath(job.clientReceipt)).data)
    && (resource == null || (resource.data.schema == 1
      && resource.data.generation == job.createdAtMs
      && get(nativeErasureGenerationPath(uid)).data.createdAtMs == job.createdAtMs));
}
match /expertPublicProfileAvatars/{uid} {
  allow get: if sparkAvatarErasureOwner(uid)
    || (request.auth != null && request.auth.uid == uid && nativeExpertCleanupAllowed()
      && (resource == null || (resource.data.schema == 1
        && resource.data.generation == get(nativeErasureGenerationPath(uid)).data.createdAtMs)));
  allow delete: if request.auth != null && request.auth.uid == uid
    && nativeErasureFreshOwner() && nativeExpertCleanupAllowed()
    && resource.data.schema == 1
    && resource.data.generation == get(nativeErasureGenerationPath(uid)).data.createdAtMs;
  allow list, create, update: if false;
}
