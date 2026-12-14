// Insert inside service cloud.firestore / databases/{database}/documents.
// This additive match is for a new, admin-owned manifest, not the proof,
// public media or feed documents. No anonymous or cross-owner reads.
match /accountErasureExpertManifests/{uid} {
  allow get: if freshSparkErasureManifestOwner(uid) && usableSparkErasureManifest();
  allow list, write: if false;
  match /pages/{page} {
    allow get: if freshSparkErasureManifestOwner(uid)
      && page.matches('^[a-f0-9]{64}_[0-9]{3}$')
      && usableSparkErasureManifest()
      && page.matches('^' + resource.data.manifestId + '_[0-9]{3}(/databases/$(database)/documents/accountErasureExpertManifests/$(uid)).data.manifestId
         == resource.data.manifestId;
    allow list, write: if false;
  }
}
function freshSparkErasureManifestOwner(uid) {
  return request.auth != null && request.auth.uid == uid
    && request.auth.token.email_verified == true
    && request.auth.token.auth_time is int
    && timestamp.value(request.auth.token.auth_time * 1000) <= request.time
    && timestamp.value(request.auth.token.auth_time * 1000) >= request.time - duration.value(5, 'm');
}
function usableSparkErasureManifest() {
  return resource.data.schema == 1
    && resource.data.manifestId is string
    && resource.data.manifestId.matches('^[a-f0-9]{64}$')
    && resource.data.expiresAt is timestamp && request.time < resource.data.expiresAt;
}
)
      && get(/databases/$(database)/documents/accountErasureExpertManifests/$(uid)).data.manifestId
         == resource.data.manifestId;
    allow list, write: if false;
  }
}
function freshSparkErasureManifestOwner(uid) {
  return request.auth != null && request.auth.uid == uid
    && request.auth.token.email_verified == true
    && request.auth.token.auth_time is int
    && timestamp.value(request.auth.token.auth_time * 1000) <= request.time
    && timestamp.value(request.auth.token.auth_time * 1000) >= request.time - duration.value(5, 'm');
}
function usableSparkErasureManifest() {
  return resource.data.schema == 1
    && resource.data.manifestId is string
    && resource.data.manifestId.matches('^[a-f0-9]{64}$')
    && resource.data.expiresAt is timestamp && request.time < resource.data.expiresAt;
}
