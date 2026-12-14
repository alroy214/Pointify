// Read-only reviewed legacy lineage and conditional exact absence witness.
// Include next to attributed Expert Rules; only a trusted auditor writes these records.
function nativeLegacyExpertClosurePath(key) {
  return /databases/$(database)/documents/accountErasureLegacyExpertClosures/$(key);
}

function nativeLegacyExpertClosureOwned(key, data) {
  let op = get(nativeErasureOperationPath(key)).data;
  return nativeErasureOwnKey(key) && nativeExpertCleanupAllowed()
    && data.schema == 1 && data.uid == request.auth.uid && data.operation == key
    && data.createdAtMs == op.createdAtMs && data.state == 'complete_fenced_legacy'
    && get(nativeErasureFencePath(key)).data.writerFenceContract == 'pointify-native-erasure-all-writers-v1'
    && data.entries is list && data.entries.size() <= 20;
}

match /accountErasureLegacyExpertClosures/{key} {
  allow get: if nativeLegacyExpertClosureOwned(key, resource.data);
  allow list, write: if false;

  match /absenceWitnesses/{id} {
    // The shared feed itself remains unreadable. Rule success witnesses only this
    // immutable, admin-attributed ID, with both absence checks at the same read.
    allow get: if id.matches('^[a-f0-9]{64}$')
      && nativeLegacyExpertClosureOwned(key, get(nativeLegacyExpertClosurePath(key)).data)
      && resource.data.keys().hasOnly(['uid', 'operation', 'createdAtMs', 'publicationId'])
      && resource.data.uid == request.auth.uid && resource.data.operation == key
      && resource.data.createdAtMs == get(nativeLegacyExpertClosurePath(key)).data.createdAtMs
      && resource.data.publicationId == id
      && !exists(nativeExpertMediaPath(id))
      && !(id in get(nativeExpertRecentFeedPath()).data.ids);
    allow list, write: if false;
  }
}
