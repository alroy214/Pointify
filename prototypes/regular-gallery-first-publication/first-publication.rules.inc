// Review-only fragment: insert at database document scope, never as a standalone Rules file.
// Both paths are private and create-only for the first Regular publication.
// regularGalleryHeads/{designId}: schema(int=1), operationId(hex64), committedAt(timestamp).
// regularGalleryOperations/{operationId}: head fields, designId(current owner slot), action(publish).
// Relies on the independent canonical /designs permission for the marker write itself.

function regularFirstHeadShape(d) {
  return d.keys().hasOnly(['schema', 'operationId', 'committedAt'])
    && d.schema is int && d.schema == 1
    && regularFirstOperationId(d.operationId)
    && d.committedAt is timestamp && d.committedAt == request.time;
}

function regularFirstOperationId(id) {
  return id is string && id.matches('^[a-f0-9]{64}$');
}

function regularFirstOperationShape(d, nonce, id) {
  return d.keys().hasOnly(['schema', 'operationId', 'committedAt', 'designId', 'action'])
    && d.schema is int && d.schema == 1
    && regularFirstOperationId(nonce) && d.operationId == nonce
    && d.designId is string && d.designId == id
    && d.action == 'publish'
    && d.committedAt is timestamp && d.committedAt == request.time;
}

function regularFirstCurrentGeneration(uid) {
  let generation = nativeErasureGenerationPath(uid);
  let before = get(generation).data.createdAtMs;
  let after = getAfter(generation).data.createdAtMs;
  let signedIn = request.auth.token.auth_time;
  return before is int && before > 0 && after is int && before == after
    && signedIn is int && signedIn > 0
    && signedIn * 1000 >= before
    && signedIn * 1000 <= request.time.toMillis();
}

function regularFirstMarkerTransition(id) {
  let marker = /databases/$(database)/documents/designs/$(id);
  let before = get(marker).data;
  let after = getAfter(marker).data;
  return owner(before.ownerUid)
    && before.ownerUid == after.ownerUid && before.slot == after.slot
    && before.slot is string && id == before.ownerUid + '_' + before.slot
    && before.version == 1 && after.version == 1 && before.hasImage == false && after.hasImage == false
    && before.status == 'draft' && after.status == 'published'
    && !('publishedAt' in before)
    && after.publishedAt == request.time && after.updatedAt == request.time
    && vectorFirstPublicationTime(before, after)
    && after.diff(before).affectedKeys().hasOnly(['status', 'updatedAt', 'publishedAt']);
}

function regularFirstHeadLinksReceipt(id, d) {
  let receipt = /databases/$(database)/documents/regularGalleryOperations/$(d.operationId);
  return !exists(receipt)
    && regularFirstOperationShape(getAfter(receipt).data, d.operationId, id);
}

function regularFirstReceiptLinksHead(nonce, id) {
  let head = /databases/$(database)/documents/regularGalleryHeads/$(id);
  let after = getAfter(head).data;
  return !exists(head) && regularFirstHeadShape(after) && after.operationId == nonce;
}

match /regularGalleryHeads/{id} {
  allow create: if verifiedAccess() && ownSlot(id)
    && regularFirstHeadShape(request.resource.data)
    && regularFirstHeadLinksReceipt(id, request.resource.data);
  allow get: if regularHideEnabled() && ownSlot(id) && regularHideCanReadHead(id, resource.data);
  allow list, update, delete: if false;
}

match /regularGalleryOperations/{nonce} {
  allow create: if verifiedAccess()
    && regularFirstOperationShape(request.resource.data, nonce, request.resource.data.designId)
    && ownSlot(request.resource.data.designId)
    && regularFirstReceiptLinksHead(nonce, request.resource.data.designId)
    && regularFirstMarkerTransition(request.resource.data.designId)
    && regularFirstCurrentGeneration(request.auth.uid);
  allow get, list, update, delete: if false;
}

// Review-only addition: integration requires default-off regularHideEnabled(),
// regularHideOwnerReadsAllowed(uid) and regularHideOwnerWritesAllowed(uid).
// Bind each to existing verified access, ordinary account/erasure/config fences.
// Neither helper nor this fragment grants a canonical designs mutation.
function regularHideOwnedPublishedMarker(id, before) {
  return owner(before.ownerUid)
    && before.slot is string && id == before.ownerUid + '_' + before.slot
    && before.status == 'published' && before.version == 1 && before.hasImage == false
    && before.publishedAt is timestamp && before.updatedAt == before.publishedAt;
}

function regularHideCanReadHead(id, head) {
  let marker = get(/databases/$(database)/documents/designs/$(id)).data;
  let generation = get(nativeErasureGenerationPath(request.auth.uid)).data.createdAtMs;
  let signedIn = request.auth.token.auth_time;
  return regularHideOwnerReadsAllowed(request.auth.uid) && regularHideOwnedPublishedMarker(id, marker)
    && generation is int && generation > 0 && signedIn is int && signedIn > 0
    && signedIn * 1000 >= generation && signedIn * 1000 <= request.time.toMillis()
    && head.schema == 1 && regularFirstOperationId(head.operationId)
    && head.committedAt == marker.publishedAt && head.committedAt.toMillis() >= generation;
}

function regularHideShape(d, publicationId) {
  return d.keys().hasOnly(['schema', 'designId', 'publicationOperationId', 'publishedAt', 'committedAt', 'action'])
    && d.schema is int && d.schema == 1 && regularFirstOperationId(publicationId)
    && d.publicationOperationId == publicationId && d.designId is string
    && d.publishedAt is timestamp && d.committedAt == request.time && d.action == 'hide';
}

function regularHideExactOriginal(d, publicationId) {
  let head = get(/databases/$(database)/documents/regularGalleryHeads/$(d.designId)).data;
  let first = get(/databases/$(database)/documents/regularGalleryOperations/$(publicationId)).data;
  let generation = get(nativeErasureGenerationPath(request.auth.uid)).data.createdAtMs;
  return d.publishedAt.toMillis() >= generation
    && head.schema == 1 && head.operationId == publicationId && head.committedAt == d.publishedAt
    && first.schema == 1 && first.operationId == publicationId && first.designId == d.designId
    && first.action == 'publish' && first.committedAt == d.publishedAt;
}

function regularHideExactMutation(d) {
  let marker = /databases/$(database)/documents/designs/$(d.designId);
  let before = get(marker).data;
  let after = getAfter(marker).data;
  return regularHideOwnedPublishedMarker(d.designId, before) && before.publishedAt == d.publishedAt
    && after.status == 'hidden' && after.updatedAt == request.time
    && after.diff(before).affectedKeys().hasOnly(['status', 'updatedAt']);
}

match /regularGalleryHideOperations/{publicationId} {
  allow create: if verifiedAccess() && regularHideEnabled()
    && regularHideShape(request.resource.data, publicationId)
    && ownSlot(request.resource.data.designId)
    && regularHideOwnerWritesAllowed(request.auth.uid)
    && regularFirstCurrentGeneration(request.auth.uid)
    && regularHideExactMutation(request.resource.data)
    && regularHideExactOriginal(request.resource.data, publicationId);
  allow get, list, update, delete: if false;
}
