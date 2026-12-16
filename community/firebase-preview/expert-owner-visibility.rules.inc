    // Owner-written projection consumed by the existing Expert V2 hosted readers.
    // The hosted reader must reject historically unattributed media before this
    // combined action becomes available. This grants no direct media access.
    function ownerExpertProjectionPath(uid) {
      let key = hashing.sha256(uid).toHexString();
      return /databases/$(database)/documents/communityAccountVisibility/$(key);
    }
    function expertVisibilityHasAttributedReaders() {
      return get(/databases/$(database)/documents/config/expertRecipeQueue)
        .data.get('requireAttributedPublicMedia', false) == true;
    }
    function isOwnerExpertProjection(d) {
      return exact(d, ['state','updatedAt','source'])
        && d.state in ['visible','hidden'] && d.updatedAt is timestamp
        && d.source == 'firebase-owner-visibility';
    }
    function expertVisibilityMovesWithVector(uid, state) {
      let next = getAfter(ownerVectorVisibilityPath(uid)).data;
      return validOwnerVectorMarker(next) && next.state == state;
    }
    function ownerExpertProjectionAfter(uid, state) {
      let projected = getAfter(ownerExpertProjectionPath(uid)).data;
      return isOwnerExpertProjection(projected) && projected.state == state
        && projected.updatedAt == request.time;
    }
    function ownerExpertProjectionChange(key) {
      return verifiedAccess() && nativeErasureOrdinaryWriteAllowed(request.auth.uid)
        && expertVisibilityHasAttributedReaders() && key == hashing.sha256(request.auth.uid).toHexString()
        && isOwnerExpertProjection(request.resource.data)
        && request.resource.data.updatedAt == request.time;
    }
    match /communityAccountVisibility/{key} {
      allow get: if verifiedAccess() && expertVisibilityHasAttributedReaders()
        && key == hashing.sha256(request.auth.uid).toHexString()
        && (resource == null || isOwnerExpertProjection(resource.data));
      allow create: if ownerExpertProjectionChange(key) && request.resource.data.state == 'hidden'
        && (expertVisibilityMovesWithVector(request.auth.uid, 'hidden')
          || (get(ownerVectorVisibilityPath(request.auth.uid)).data.state == 'hidden'
            && allVectorSlotsSettled(request.auth.uid, 'published')));
      allow update: if ownerExpertProjectionChange(key) && isOwnerExpertProjection(resource.data)
        && resource.data.state != request.resource.data.state
        && expertVisibilityMovesWithVector(request.auth.uid, request.resource.data.state)
        && (request.resource.data.state == 'hidden' || operatorVectorAllowsRestore(request.auth.uid));
      // Existing separately scoped deletion rules still apply. No ordinary list/delete.
      allow list, delete: if false;
    }
