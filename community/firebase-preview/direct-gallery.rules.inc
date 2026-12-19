// Candidate for the existing Preview project. Add within documents scope.
// Public documents contain only opaque IDs, kind and publication timestamps.
// Native owner IDs and Firebase document paths must stay in the binding collection.
function galleryLive() {
  return publicCatalog()
    && get(/databases/$(database)/documents/config/communityGallery).data.enabled == true;
}

function galleryEntryShape(d) {
  return d.keys().hasAll(['kind', 'publishedAt'])
    && d.keys().hasOnly(['kind', 'publishedAt'])
    && d.kind in ['vector', 'expert']
    && d.publishedAt is timestamp && d.publishedAt <= request.time;
}

function galleryMarkerAllows(path, projectedPresent) {
  return projectedPresent is bool
    && (projectedPresent ? get(path).data.get('state', '') == 'visible' : !exists(path));
}

function galleryAccountAllowsRead(uid, visibility) {
  let key = nativeErasureKey(uid).lower();
  let vectorPath = /databases/$(database)/documents/communityVectorAccountVisibility/$(uid);
  return !exists(nativeErasureOperationPath(key))
    && !exists(nativeErasureOperationPath(key.upper()))
    && galleryMarkerAllows(vectorPath, visibility.vector)
    && galleryMarkerAllows(ownerVectorVisibilityPath(uid), visibility.owner);
}

function galleryVectorVisible(id, publishedAt, visibility) {
  let source = get(/databases/$(database)/documents/designs/$(id)).data;
  return source.status == 'published' && source.version == 1 && source.hasImage == false
    && source.publishedAt == publishedAt && galleryAccountAllowsRead(source.ownerUid, visibility);
}

function galleryExpertVisible(id, uid, publishedAt, visibility) {
  let source = get(/databases/$(database)/documents/expertV2PublicMedia/$(id)).data;
  let key = hashing.sha256(uid).toHexString().lower();
  let marker = /databases/$(database)/documents/communityAccountVisibility/$(key);
  return source.status == 'published' && source.ownerKey == key
    && source.get('publicationVisibility', 'visible') == 'visible'
    && source.publishedAt == publishedAt && source.mime == 'image/png'
    && source.hotspotX >= 0 && source.hotspotX <= 0.99
    && source.hotspotY >= 0 && source.hotspotY <= 0.99
    && galleryAccountAllowsRead(uid, visibility) && galleryMarkerAllows(marker, visibility.expert);
}

function galleryCanonicalVisible(id, d) {
  let binding = get(/databases/$(database)/documents/communityGalleryBindings/$(id)).data;
  return binding.kind == d.kind && binding.publishedAt == d.publishedAt
    && binding.sourceId is string && binding.visibility is map
    && ((d.kind == 'vector' && binding.sourceId.matches('^[A-Za-z0-9_-]{1,128}_(10|[1-9])$')
        && galleryVectorVisible(binding.sourceId, d.publishedAt, binding.visibility))
      || (d.kind == 'expert' && binding.sourceId.matches('^[a-f0-9]{64}$')
        && binding.ownerUid is string && binding.ownerUid.matches('^[A-Za-z0-9_-]{1,128}$')
        && galleryExpertVisible(binding.sourceId, binding.ownerUid, d.publishedAt, binding.visibility)));
}

match /communityGalleryCandidates/latest {
  // A separately built bounded index of opaque candidates only, not authority
  // to display a result. Each candidate must pass an exact public entry read below.
  allow get: if galleryLive() && resource.data.keys().hasOnly(['schema', 'ids'])
    && resource.data.schema == 1 && resource.data.ids is list && resource.data.ids.size() <= 24;
  allow list, write: if false;
}

match /communityGalleryEntries/{id} {
  allow get: if galleryLive() && id.matches('^[a-f0-9]{64}$')
    && galleryEntryShape(resource.data) && galleryCanonicalVisible(id, resource.data);
  allow list, write: if false;
}

match /communityGalleryBindings/{id} {
  allow read, write: if false;
}

// Reserved for the exact Expert PNG projection review (#315).
// No approved guest grant or Rules-bound writer exists yet.
match /communityGalleryExpertAssets/{id} {
  allow read, write: if false;
}
