// Vector erasure only after the accepted native operation, trusted account generation,
// prepared fence, and independently sealed complete per-slot census.
// A slot containing a third-party leaf is deliberately not readable/deletable here.
function nativeVectorSlot(id) {
  let components = id.split('_');
  return components[components.size() - 1];
}

function nativeVectorSlotId(id, uid, slot) {
  return slot in ['1','2','3','4','5','6','7','8','9','10'] && id == uid + '_' + slot;
}

function nativeVectorDesign(id) {
  return /databases/$(database)/documents/designs/$(id);
}

function nativeVectorLeaf(id, collection, leaf) {
  return /databases/$(database)/documents/designs/$(id)/$(collection)/$(leaf);
}

function nativeVectorSlotProof(key, slot) {
  return /databases/$(database)/documents/accountErasureVectorProofs/$(key)/slots/$(slot);
}

function nativeVectorOperationReady(key, uid, generation) {
  let op = get(nativeErasureOperationPath(key)).data;
  return nativeErasureOwnKey(key)
    && op.schema == 1 && op.uid == uid && op.state == 'requested'
    && op.createdAtMs == generation
    && get(nativeErasureGenerationPath(uid)).data.createdAtMs == generation
    && nativeErasureFenceMatches(key, uid, generation);
}

function nativeVectorSealedOwnerLeaves(proof, key, uid) {
  return proof.keys().hasOnly(['schema','uid','operation','createdAtMs','revision','paths','state'])
    && proof.schema == 1 && proof.uid == uid && proof.operation == key
    && proof.createdAtMs is int && proof.createdAtMs > 0
    && proof.revision is string && proof.revision.matches('^[a-f0-9]{64}$')
    && proof.state == 'complete_fenced_slot' && proof.paths is list
    && proof.paths.size() == proof.paths.toSet().size()
    && proof.paths.hasOnly(['payload/icon', 'stars/' + uid, 'reactions/' + uid,
                            'comments/' + uid, 'reports/' + uid])
    && nativeVectorOperationReady(key, uid, proof.createdAtMs);
}

function nativeVectorOwnProof(id) {
  let uid = request.auth.uid;
  let slot = nativeVectorSlot(id);
  let key = nativeErasureKey(uid);
  return nativeVectorSlotId(id, uid, slot)
    && nativeVectorSealedOwnerLeaves(get(nativeVectorSlotProof(key, slot)).data, key, uid);
}

function nativeVectorMatchesOwner(data, id) {
  return data.ownerUid == request.auth.uid && data.slot == nativeVectorSlot(id);
}

function nativeVectorLeavesGoneAfter(id) {
  let uid = request.auth.uid;
  return !existsAfter(nativeVectorLeaf(id, 'payload', 'icon'))
    && !existsAfter(nativeVectorLeaf(id, 'stars', uid))
    && !existsAfter(nativeVectorLeaf(id, 'reactions', uid))
    && !existsAfter(nativeVectorLeaf(id, 'comments', uid))
    && !existsAfter(nativeVectorLeaf(id, 'reports', uid));
}

function nativeVectorReviewedLeaf(id, collection, leaf) {
  let uid = request.auth.uid;
  let slot = nativeVectorSlot(id);
  let key = nativeErasureKey(uid);
  return nativeVectorOwnProof(id)
    && collection + '/' + leaf in get(nativeVectorSlotProof(key, slot)).data.paths;
}

match /accountErasureVectorProofs/{key}/slots/{slot} {
  allow get: if request.auth != null && request.auth.token.email_verified == true
    && nativeVectorSealedOwnerLeaves(resource.data, key, request.auth.uid)
    && slot in ['1','2','3','4','5','6','7','8','9','10'];
  allow list, write: if false;
}

match /designs/{id} {
  // Existing normal allow clauses still need the ordinary writer/read fences.
  allow get: if request.auth != null && request.auth.token.email_verified == true
    && nativeVectorOwnProof(id) && (resource == null || nativeVectorMatchesOwner(resource.data, id));
  allow delete: if nativeErasureFreshOwner() && nativeVectorOwnProof(id)
    && nativeVectorMatchesOwner(resource.data, id) && nativeVectorLeavesGoneAfter(id);

  match /{collection}/{leaf} {
    allow get: if request.auth != null && request.auth.token.email_verified == true
      && nativeVectorReviewedLeaf(id, collection, leaf)
      && (resource == null || nativeVectorMatchesOwner(get(nativeVectorDesign(id)).data, id));
    allow delete: if nativeErasureFreshOwner() && nativeVectorReviewedLeaf(id, collection, leaf)
      && nativeVectorMatchesOwner(get(nativeVectorDesign(id)).data, id);
  }
}
