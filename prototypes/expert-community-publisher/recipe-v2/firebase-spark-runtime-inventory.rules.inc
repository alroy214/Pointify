function nativeErasureRuntimeInventoryMatches(data) {
  let key = nativeErasureKey(data.uid);
  let seal = get(/databases/$(database)/documents/accountErasureRuntimeInventories/$(key)).data;
  return seal.schema == 1 && seal.uid == data.uid && seal.operation == key
    && seal.createdAtMs == data.createdAtMs && seal.state == 'complete_fenced_owner_inventory'
    && data.inventoryRevision is string && data.inventoryRevision.matches('^[a-f0-9]{64}$')
    && data.inventoryRevision == seal.revision;
}

// Candidate Preview read contract only; include inside the default database documents match.
// Only trusted operators write these documents. Never mark an inventory ready
// unless canonical, legacy, public-surface and all-writer evidence is complete.
function nativeErasureRuntimeProofOwner(key, proof) {
  return nativeErasureOwnKey(key) && request.auth.token.email_verified == true
    && proof.schema == 1 && proof.uid == request.auth.uid && proof.operation == key
    && proof.createdAtMs == get(nativeErasureGenerationPath(request.auth.uid)).data.createdAtMs;
}

match /accountErasureRuntimeInventories/{key} {
  allow get: if nativeErasureRuntimeProofOwner(key, resource.data)
    && resource.data.state == 'complete_fenced_owner_inventory';
  allow list, create, update, delete: if false;
}

match /accountErasureRuntimeVectorAbsence/{key} {
  allow get: if nativeErasureRuntimeProofOwner(key, resource.data)
    && resource.data.state == 'independently_verified_absent'
    && resource.data.clientReceipt == get(nativeErasureOperationPath(key)).data.clientReceipt;
  allow list, create, update, delete: if false;
}
