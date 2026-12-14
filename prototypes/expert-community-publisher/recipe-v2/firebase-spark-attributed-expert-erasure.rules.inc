// Native deletion of attributed Expert media only. Legacy records without a
// trusted owner key still require the independently reviewed legacy manifest.
// Merge inside the canonical documents match alongside the live legacy rules.
function nativeExpertCleanupAllowed() {
  let uid = request.auth.uid;
  let key = nativeErasureKey(uid);
  let op = get(nativeErasureOperationPath(key)).data;
  return request.auth.token.email_verified == true
    && op.schema == 1 && op.uid == uid && op.state == 'requested'
    && op.createdAtMs is int && op.createdAtMs > 0
    && get(nativeErasureGenerationPath(uid)).data.createdAtMs == op.createdAtMs
    && nativeErasureFenceMatches(key, uid, op.createdAtMs);
}

function nativeExpertOwner(data) {
  return data.ownerKey == hashing.sha256(request.auth.uid).toHexString();
}

function nativeExpertMediaPath(id) {
  return /databases/$(database)/documents/expertV2PublicMedia/$(id);
}

function nativeExpertRecentFeedPath() {
  return /databases/$(database)/documents/expertV2PublicFeed/recent;
}

function nativeExpertRemovedExactlyOne(before, after, removed) {
  return before is list && before.size() <= 20 && after is list
    && removed.size() == 1 && before.size() == after.size() + 1
    && after == before.removeAll(removed)
    && request.resource.data.diff(resource.data).affectedKeys().hasOnly(['ids']);
}

function nativeExpertUnlinksOwnedMedia(id) {
  let media = nativeExpertMediaPath(id);
  return id is string && id.matches('^[a-f0-9]{64}$')
    && nativeExpertOwner(get(media).data) && get(media).data.status == 'published'
    && !existsAfter(media);
}

function nativeExpertSafeFeedUnlink() {
  let before = resource.data.ids;
  let after = request.resource.data.ids;
  let removed = before.removeAll(after);
  return nativeExpertRemovedExactlyOne(before, after, removed)
    && nativeExpertUnlinksOwnedMedia(removed[0]);
}

match /expertV2PublicMedia/{id} {
  // Firestore must prove ownerKey equality from the query, not filter rows afterwards.
  // This avoids a cross-account direct lookup or unverifiable absence GET.
  allow list: if request.auth != null && request.query.limit <= 20
    && nativeExpertCleanupAllowed() && nativeExpertOwner(resource.data);
  allow delete: if nativeErasureFreshOwner() && nativeExpertCleanupAllowed()
    && id.matches('^[a-f0-9]{64}$') && resource.data.status == 'published'
    && nativeExpertOwner(resource.data) && !(id in getAfter(nativeExpertRecentFeedPath()).data.ids);
}

match /expertV2PublicFeed/recent {
  // No read or general update to the shared feed; only unlink the one removed owned record.
  allow update: if nativeErasureFreshOwner() && nativeExpertCleanupAllowed() && nativeExpertSafeFeedUnlink();
}
