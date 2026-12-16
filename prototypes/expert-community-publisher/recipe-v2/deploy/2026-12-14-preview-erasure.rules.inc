    // Native erasure authority from Pointify PR #218, scope-bound to Preview.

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
        && fence.createdAtMs == generation && fence.state == 'ready'
        // Immutable, trusted evidence of the actual all-writer fence. No client may mint it.
        && fence.writerFenceContract == 'pointify-native-erasure-all-writers-v1';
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

    function nativeErasureValidRequest(data) {
      return data.keys().hasAll(['schema', 'uid', 'createdAtMs', 'clientReceipt', 'state', 'requestedAt'])
        && data.keys().hasOnly(['schema', 'uid', 'createdAtMs', 'clientReceipt', 'state', 'requestedAt'])
        && data.schema == 1
        && data.uid == request.auth.uid
        && data.createdAtMs is int && data.createdAtMs > 0
        && data.createdAtMs == get(nativeErasureGenerationPath(request.auth.uid)).data.createdAtMs
        && nativeErasureFenceMatches(nativeErasureKey(data.uid), data.uid, data.createdAtMs)
        && data.state == 'requested'
        && data.requestedAt == request.time
        && nativeErasureOpaqueReceipt(data.clientReceipt);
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
      allow create: if nativeErasureOwnKey(key) && nativeErasureFreshOwner()
        && nativeErasureValidRequest(request.resource.data)
        && nativeErasureNewPairedReceipt(request.resource.data);
      allow list, update, delete: if false;
    }

    match /communityAccountErasureClientReceipts/{receipt} {
      // Opaque capability, exact GET only: never returns owner, job ID or timestamps.
      allow get: if nativeErasureOpaqueReceipt(receipt) && nativeErasureInProcess(resource.data);
      allow create: if nativeErasureFreshOwner() && nativeErasureOpaqueReceipt(receipt)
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

    // Candidate only. Compose with the exact live rules and existing deletion
    // fence; this is NOT a deployable standalone ruleset.
    // Proof fields must come from an authoritative closed owner/alias/descendant census
    // after ordinary profile, handle, and descendant writers are fenced.
    // No minting or updating the proof is authorized to any client.
    match /accountErasureProfileProofs/{operation} {
      allow get: if request.auth != null && request.auth.token.email_verified == true
        && resource.data.ownerUid == request.auth.uid
        && resource.data.operation == operation
        && resource.data.schema == 1
        && sparkProfileCleanupOperation(request.auth.uid) == operation
        && nativeErasureFenceMatches(operation, request.auth.uid, resource.data.createdAtMs);
      allow list, write: if false;
    }
    function sparkProfileCleanupOperation(uid) {
      return hashing.sha256('pointify-preview-erasure:' + uid).toHexString();
    }
    function sparkProfileCleanupProof(uid) {
      return get(/databases/$(database)/documents/accountErasureProfileProofs/$(sparkProfileCleanupOperation(uid))).data;
    }
    // An existing owner-private reads/fence integration must ensure the exact
    // profile and claimed handle are readable after deletion for independent
    // absence proof. Do not allow arbitrary handle lookups through this function.
    function sparkProfileCleanupMayDelete(uid, handle) {
      let key = sparkProfileCleanupOperation(uid);
      let proof = sparkProfileCleanupProof(uid);
      let job = get(/databases/$(database)/documents/communityAccountErasureOperations/$(key)).data;
      return request.auth != null && request.auth.uid == uid
        && request.auth.token.email_verified == true
        && request.auth.token.auth_time is int
        && timestamp.value(request.auth.token.auth_time * 1000) <= request.time
        && timestamp.value(request.auth.token.auth_time * 1000) >= request.time - duration.value(5, 'm')
        && job.schema == 1 && job.state == 'requested' && job.uid == uid
        && nativeErasureFenceMatches(key, uid, job.createdAtMs)
        && get(nativeErasureGenerationPath(uid)).data.createdAtMs == job.createdAtMs
        && proof.schema == 1 && proof.operation == key && proof.ownerUid == uid
        && proof.createdAtMs == job.createdAtMs
        && proof.handle == handle && proof.state == 'canonical_only_no_descendants'
        && get(/databases/$(database)/documents/handles/$(handle)).data.uid == uid
        && get(/databases/$(database)/documents/profiles/$(uid)).data.handle == handle
        && get(/databases/$(database)/documents/profiles/$(uid)).data.displayName == handle
        && !existsAfter(/databases/$(database)/documents/handles/$(handle))
        && !existsAfter(/databases/$(database)/documents/profiles/$(uid));
    }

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

    // Candidate only, include at databases/{database}/documents scope.
    // Depends on firebase-spark-native-erasure-intake.rules.inc and complete
    // writer fences. No create/update, collection list, or peer payload read.
    function nativeCanonicalLeafProof(uid) {
      let key = nativeErasureKey(uid);
      return get(/databases/$(database)/documents/accountErasureCanonicalLeavesProofs/$(key)).data;
    }
    function nativeCanonicalLeafAuthorized(uid) {
      let key = nativeErasureKey(uid);
      let job = get(/databases/$(database)/documents/communityAccountErasureOperations/$(key)).data;
      let proof = nativeCanonicalLeafProof(uid);
      return nativeErasureFreshOwner() && request.auth.uid == uid
        && job.schema == 1 && job.uid == uid && job.state == 'requested'
        && nativeErasureFenceMatches(key, uid, job.createdAtMs)
        && get(nativeErasureGenerationPath(uid)).data.createdAtMs == job.createdAtMs
        && proof.schema == 1 && proof.ownerUid == uid && proof.operation == key
        && proof.createdAtMs == job.createdAtMs && proof.state == 'closed_canonical_no_descendants'
        && proof.boardSlots is list && proof.boardSlots.size() <= 10
        && proof.socialPaths is list && proof.socialPaths.size() <= 8;
    }
    match /accountErasureCanonicalLeavesProofs/{key} {
      allow get: if nativeErasureOwnKey(key)
        && nativeCanonicalLeafAuthorized(request.auth.uid);
      allow list, write: if false;
    }
    match /expertPresetEntitlements/{uid} {
      allow get: if nativeCanonicalLeafAuthorized(uid);
      allow delete: if nativeCanonicalLeafAuthorized(uid)
        && resource.data.keys().hasOnly(['enabled', 'slot'])
        && resource.data.enabled is bool && resource.data.slot.matches('^b(0[1-9]|10)$');
    }
    match /expertPresetBoard/{slot} {
      allow get: if request.auth != null && slot.matches('^b(0[1-9]|10)$')
        && nativeCanonicalLeafAuthorized(request.auth.uid)
        && slot in nativeCanonicalLeafProof(request.auth.uid).boardSlots
        && (resource == null || resource.data.ownerUid == request.auth.uid);
      allow delete: if request.auth != null && slot.matches('^b(0[1-9]|10)$')
        && nativeCanonicalLeafAuthorized(request.auth.uid)
        && slot in nativeCanonicalLeafProof(request.auth.uid).boardSlots
        && resource.data.ownerUid == request.auth.uid;
    }
    match /expertRecipeRequests/{uid}/slots/{slot} {
      allow get: if slot.matches('^([1-9]|10)$') && nativeCanonicalLeafAuthorized(uid)
        && (resource == null || resource.data.ownerUid == uid);
      allow delete: if slot.matches('^([1-9]|10)$') && nativeCanonicalLeafAuthorized(uid)
        && resource.data.ownerUid == uid
        && resource.data.keys().hasOnly(['ownerUid','createdAt','recipe']);
    }
    match /profiles/{uid}/blocks/{target} {
      allow get, delete: if target.matches('^[A-Za-z0-9_-]{1,128}$')
        && nativeCanonicalLeafAuthorized(uid)
        && ('profiles/' + uid + '/blocks/' + target) in nativeCanonicalLeafProof(uid).socialPaths;
    }
    match /designs/{design}/{kind}/{uid} {
      allow get, delete: if design.matches('^[A-Za-z0-9_-]{1,128}_([1-9]|10)$')
        && kind in ['stars','reactions','reports','comments']
        && nativeCanonicalLeafAuthorized(uid)
        && ('designs/' + design + '/' + kind + '/' + uid) in nativeCanonicalLeafProof(uid).socialPaths;
    }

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
          && page.matches('^' + resource.data.manifestId + '_[0-9]{3}$')
          && get(/databases/$(database)/documents/accountErasureExpertManifests/$(uid)).data.manifestId
             == resource.data.manifestId;
        allow list, write: if false;
      }
    }

    function freshSparkErasureManifestOwner(uid) {
      return request.auth != null && request.auth.uid == uid
        && request.auth.token.email_verified == true
        && nativeErasureFenceMatches(nativeErasureKey(uid), uid, get(nativeErasureGenerationPath(uid)).data.createdAtMs)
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

