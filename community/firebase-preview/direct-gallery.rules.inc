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

// Exact Expert PNG guest candidate. The protected projector is not yet wired.
// A missing binding, absent or false per-object gate, or unknown state denies.
function galleryExpertAssetId(value) {
  return value is string && value.matches('^[a-f0-9]{64}$');
}

function galleryExpertAssetFields(data, keys) {
  return data is map && data.keys().hasAll(keys) && data.keys().hasOnly(keys);
}

function galleryExpertAssetBounds(d) {
  return galleryExpertAssetFields(
      d, ['schema','publicationId','mime','sha256','hotspotX','hotspotY','payload'])
    && d.schema is int && d.schema == 1 && galleryExpertAssetId(d.publicationId)
    && d.mime == 'image/png' && galleryExpertAssetId(d.sha256)
    && (d.hotspotX is int || d.hotspotX is float) && d.hotspotX >= 0 && d.hotspotX <= 0.99
    && (d.hotspotY is int || d.hotspotY is float) && d.hotspotY >= 0 && d.hotspotY <= 0.99
    && d.payload is bytes && d.payload.size() >= 8 && d.payload.size() <= 262144;
}

function galleryExpertAssetBindingShape(b) {
  return galleryExpertAssetFields(
      b, ['schema','ownerUid','generation','sourceId','publishedAt','visibility','guestAssetReadEnabled'])
    && b.schema is int && b.schema == 1
    && b.guestAssetReadEnabled is bool && b.guestAssetReadEnabled == true
    && b.ownerUid is string && b.ownerUid.matches('^[A-Za-z0-9_-]{1,128}$')
    && b.generation is int && b.generation > 0 && galleryExpertAssetId(b.sourceId)
    && b.publishedAt is timestamp && b.publishedAt <= request.time
    && galleryExpertAssetFields(b.visibility, ['vector','owner','expert'])
    && b.visibility.vector is bool && b.visibility.owner is bool && b.visibility.expert is bool;
}

function galleryExpertAssetAccountCurrent(b) {
  let uid = b.ownerUid;
  let erasure = nativeErasureKey(uid).lower();
  let ownerKey = hashing.sha256(uid).toHexString().lower();
  let legacyMarker = /databases/$(database)/documents/communityVectorAccountVisibility/$(uid);
  let expertMarker = /databases/$(database)/documents/communityAccountVisibility/$(ownerKey);
  // Eight reads: generation, two operations, two fences, three visibility markers.
  return get(nativeErasureGenerationPath(uid)).data.createdAtMs == b.generation
    && !exists(nativeErasureOperationPath(erasure))
    && !exists(nativeErasureOperationPath(erasure.upper()))
    && !exists(nativeErasureFencePath(erasure))
    && !exists(nativeErasureFencePath(erasure.upper()))
    && galleryMarkerAllows(legacyMarker, b.visibility.vector)
    && galleryMarkerAllows(ownerVectorVisibilityPath(uid), b.visibility.owner)
    && galleryMarkerAllows(expertMarker, b.visibility.expert);
}

function galleryExpertAssetCanonicalCurrent(b, d) {
  let source = get(/databases/$(database)/documents/expertV2PublicMedia/$(b.sourceId)).data;
  let ownerKey = hashing.sha256(b.ownerUid).toHexString().lower();
  return source.ownerKey == ownerKey && source.status == 'published'
    && source.get('publicationVisibility', 'visible') == 'visible'
    && source.publishedAt == b.publishedAt && source.mime == d.mime
    && source.sha256 == d.sha256 && source.hotspotX == d.hotspotX && source.hotspotY == d.hotspotY
    && source.payload == d.payload;
}

function galleryExpertAssetCurrent(id, d) {
  let b = get(/databases/$(database)/documents/communityGalleryExpertAssetBindings/$(id)).data;
  // One private binding, one canonical document and eight account reads = ten.
  // No global-config read: bounded writer retires or disables the binding itself.
  return galleryExpertAssetBindingShape(b) && b.sourceId == d.publicationId
    && galleryExpertAssetCanonicalCurrent(b, d) && galleryExpertAssetAccountCurrent(b);
}

match /communityGalleryExpertAssets/{id} {
  allow get: if galleryExpertAssetId(id) && galleryExpertAssetBounds(resource.data)
    && galleryExpertAssetCurrent(id, resource.data);
  allow list, write: if false;
}

match /communityGalleryExpertAssetBindings/{id} {
  allow read, write: if false;
}
