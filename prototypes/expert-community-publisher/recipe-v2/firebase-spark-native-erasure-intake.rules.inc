// Account erasure intake only. Include inside the default Firestore documents match.
// Deploy only alongside the corresponding ordinary access fences on every writer,
// and the audited deletion-only readers/writers. This fragment never deletes data.
function nativeErasureKey(uid) {
  return hashing.sha256('pointify-preview-erasure:' + uid).toHexString();
}

function nativeErasureOperationPath(key) {
  return /databases/$(database)/documents/communityAccountErasureOperations/$(key);
}

function nativeErasureReceiptPath(receipt) {
  return /databases/$(database)/documents/communityAccountErasureClientReceipts/$(receipt);
}

function nativeErasureGenerationPath(uid) {
  return /databases/$(database)/documents/communityAccountErasureAccountGenerations/$(uid);
}

function nativeErasureFencePath(key) {
  return /databases/$(database)/documents/communityAccountErasureOwnerFences/$(key);
}

function nativeErasureFenceMatches(key, uid, generation) {
  let fence = get(nativeErasureFencePath(key)).data;
  return fence.schema == 1 && fence.operation == key && fence.uid == uid
    && fence.createdAtMs == generation && fence.state == 'ready';
}

function nativeErasureOwnKey(key) {
  return request.auth != null && key == nativeErasureKey(request.auth.uid);
}

function nativeErasureFreshOwner() {
  return request.auth != null
    && request.auth.token.email_verified == true
    && request.auth.token.auth_time is int
    && timestamp.value(request.auth.token.auth_time * 1000) <= request.time
    && timestamp.value(request.auth.token.auth_time * 1000) >= request.time - duration.value(5, 'm');
}

function nativeErasureOpaqueReceipt(receipt) {
  return receipt is string && receipt.matches('^[a-f0-9]{64}$');
}

// Fresh authentication for consent, without a publication/email-verification gate.
function nativeErasureFreshRequestOwner() {
  return request.auth != null
    && request.auth.token.auth_time is int
    && timestamp.value(request.auth.token.auth_time * 1000) <= request.time
    && timestamp.value(request.auth.token.auth_time * 1000) >= request.time - duration.value(5, 'm');
}

// This is only consent. A client-supplied generation is not trusted cleanup evidence.
function nativeErasurePreparingRequest(data) {
  return data.keys().hasAll(['schema','uid','createdAtMs','clientReceipt','state','requestedAt'])
    && data.keys().hasOnly(['schema','uid','createdAtMs','clientReceipt','state','requestedAt'])
    && data.schema == 1 && data.uid == request.auth.uid
    && data.createdAtMs is int && data.createdAtMs > 0
    && data.state == 'preparing' && data.requestedAt == request.time
    && nativeErasureOpaqueReceipt(data.clientReceipt);
}

function nativeErasureValidRequest(data) {
  return nativeErasurePreparingRequest(data) || (nativeErasureFreshOwner()
    && data.keys().hasAll(['schema', 'uid', 'createdAtMs', 'clientReceipt', 'state', 'requestedAt', 'v2FreezeRevision', 'inventoryRevision'])
    && data.keys().hasOnly(['schema', 'uid', 'createdAtMs', 'clientReceipt', 'state', 'requestedAt', 'v2FreezeRevision', 'inventoryRevision'])
    && data.schema == 1
    && data.uid == request.auth.uid
    && data.createdAtMs is int && data.createdAtMs > 0
    && data.createdAtMs == get(nativeErasureGenerationPath(request.auth.uid)).data.createdAtMs
    && nativeErasureFenceMatches(nativeErasureKey(data.uid), data.uid, data.createdAtMs)
    && nativeErasureRuntimeInventoryMatches(data)
    && data.state == 'requested'
    && data.requestedAt == request.time
    && nativeErasureOpaqueReceipt(data.clientReceipt)
    && nativeV2FreezeClosedOnAdmission(data));
}

function nativeErasureInProcess(data) {
  return data.keys().hasOnly(['state']) && data.state == 'in_process';
}

function nativeErasureNewPairedReceipt(data) {
  let path = nativeErasureReceiptPath(data.clientReceipt);
  return !exists(path) && existsAfter(path) && nativeErasureInProcess(getAfter(path).data);
}

function nativeErasureNewPairedRequest(receipt) {
  let path = nativeErasureOperationPath(nativeErasureKey(request.auth.uid));
  return !exists(path) && existsAfter(path)
    && nativeErasureValidRequest(getAfter(path).data)
    && getAfter(path).data.clientReceipt == receipt;
}

match /communityAccountErasureOperations/{key} {
  allow get: if nativeErasureOwnKey(key);
  allow create: if nativeErasureOwnKey(key) && nativeErasureFreshRequestOwner()
    && nativeErasureValidRequest(request.resource.data)
    && nativeErasureNewPairedReceipt(request.resource.data);
  allow list, update, delete: if false;
}

match /communityAccountErasureClientReceipts/{receipt} {
  // Opaque capability, exact GET only: never returns owner, job ID or timestamps.
  allow get: if nativeErasureOpaqueReceipt(receipt) && (nativeErasureInProcess(resource.data)
    || (resource.data.keys().hasOnly(['state']) && resource.data.state == 'verified_deleted'));
  allow create: if nativeErasureFreshRequestOwner() && nativeErasureOpaqueReceipt(receipt)
    && nativeErasureInProcess(request.resource.data)
    && nativeErasureNewPairedRequest(receipt);
  // The device cannot mark completion, change a receipt, or enumerate receipts.
  allow list, update, delete: if false;
}

match /communityAccountErasureAccountGenerations/{uid} {
  // Auth creation time is not a client claim. Only the reviewed trusted import can write these.
  allow read, write: if false;
}


function nativeErasureProgressShape(key, data) {
  let operation = get(nativeErasureOperationPath(key)).data;
  return data.keys().hasAll(['schema', 'uid', 'createdAtMs', 'clientReceipt', 'ordinal', 'revision', 'updatedAt'])
    && data.keys().hasOnly(['schema', 'uid', 'createdAtMs', 'clientReceipt', 'ordinal', 'revision', 'updatedAt'])
    && data.schema == 1 && operation.schema == 1 && operation.state == 'requested'
    && data.uid == request.auth.uid && operation.uid == data.uid
    && data.createdAtMs is int && data.createdAtMs == operation.createdAtMs
    && data.createdAtMs == get(nativeErasureGenerationPath(data.uid)).data.createdAtMs
    && data.clientReceipt == operation.clientReceipt && nativeErasureOpaqueReceipt(data.clientReceipt)
    && nativeErasureFenceMatches(key, data.uid, data.createdAtMs)
    && data.ordinal is int && data.ordinal >= 0 && data.ordinal <= 7
    && data.revision is int && data.revision == data.ordinal
    && data.updatedAt == request.time;
}

match /communityAccountErasureOwnerProgress/{key} {
  // Advisory progress only. Completion still requires independent absence checks.
  allow get: if nativeErasureOwnKey(key);
  allow create: if nativeErasureOwnKey(key) && nativeErasureProgressShape(key, request.resource.data)
    && request.resource.data.ordinal == 1;
  allow update: if nativeErasureOwnKey(key) && nativeErasureProgressShape(key, request.resource.data)
    && request.resource.data.diff(resource.data).affectedKeys().hasOnly(['ordinal', 'revision', 'updatedAt'])
    && request.resource.data.ordinal == resource.data.ordinal + 1;
  allow list, delete: if false;
}

match /communityAccountErasureOwnerFences/{key} {
  // Trusted readiness is provisioned before consent; it is not itself an active request.
  allow get: if nativeErasureOwnKey(key);
  allow list, write: if false;
}

// Existing ordinary authorization must call these in its own allow conditions;
// separate allow rules do not restrict another matching allow.
function nativeErasureOrdinaryReadAllowed(uid) {
  return !exists(nativeErasureOperationPath(nativeErasureKey(uid)));
}

function nativeErasureOrdinaryWriteAllowed(uid) {
  return !existsAfter(nativeErasureOperationPath(nativeErasureKey(uid)));
}
