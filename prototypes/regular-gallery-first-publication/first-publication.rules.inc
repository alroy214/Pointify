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
  allow get, list, update, delete: if false;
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
