// Exact owner erasure only. The normal writer is a trusted Preview transaction.
function sparkAvatarErasureOwner(uid) {
  let job = get(nativeErasureOperationPath(nativeErasureKey(uid))).data;
  return request.auth != null && request.auth.uid == uid
    && job.uid == uid && job.schema == 1
    && job.state in ['preparing', 'requested'];
}
match /expertPublicProfileAvatars/{uid} {
  allow get, delete: if sparkAvatarErasureOwner(uid);
  allow list, create, update: if false;
}
