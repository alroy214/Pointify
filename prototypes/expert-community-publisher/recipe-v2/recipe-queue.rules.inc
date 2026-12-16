    // Only a fixed-size, numeric generation recipe may enter the queue.
    function nativeV2RecipeWriterIsOpen(uid) {
      let key = hashing.sha256('pointify-preview-erasure:' + uid).toHexString();
      return !existsAfter(/databases/$(database)/documents/communityAccountErasureOperations/$(key));
    }
    function expertRecipeQueueEnabled(uid) {
      let cfg = get(/databases/$(database)/documents/config/expertRecipeQueue).data;
      return cfg.enabled == true && cfg.pilotUids is list
        && cfg.pilotUids.size() > 0 && cfg.pilotUids.size() <= 10 && uid in cfg.pilotUids;
    }
    function recipeInt(v, low, high) {
      return v is int && v >= low && v <= high;
    }
    function recipeTokens(t) {
      return t is list && t.size() == 12 && recipeInt(t[0], 3, 10946)
        && (t[1] == 0 || (t[0] != 0 && recipeInt(t[1], 3, 10946)))
        && (t[2] == 0 || (t[1] != 0 && recipeInt(t[2], 3, 10946)))
        && (t[3] == 0 || (t[2] != 0 && recipeInt(t[3], 3, 10946)))
        && (t[4] == 0 || (t[3] != 0 && recipeInt(t[4], 3, 10946)))
        && (t[5] == 0 || (t[4] != 0 && recipeInt(t[5], 3, 10946)))
        && (t[6] == 0 || (t[5] != 0 && recipeInt(t[6], 3, 10946)))
        && (t[7] == 0 || (t[6] != 0 && recipeInt(t[7], 3, 10946)))
        && (t[8] == 0 || (t[7] != 0 && recipeInt(t[8], 3, 10946)))
        && (t[9] == 0 || (t[8] != 0 && recipeInt(t[9], 3, 10946)))
        && (t[10] == 0 || (t[9] != 0 && recipeInt(t[10], 3, 10946)))
        && (t[11] == 0 || (t[10] != 0 && recipeInt(t[11], 3, 10946)));
    }
    function validExpertRecipeRequest(d, uid) {
      let r = d.recipe;
      return exact(d, ['ownerUid','createdAt','recipe'])
        && d.ownerUid == uid && d.createdAt == request.time
        && r is map
        && exact(r, ['version','model','tokenIds','seed','format','motion','hotX','hotY'])
        && recipeInt(r.version, 2, 2) && recipeInt(r.model, 1, 1)
        && recipeTokens(r.tokenIds) && recipeInt(r.seed, 0, 4294967295)
        && recipeInt(r.format, 0, 1) && recipeInt(r.motion, 0, 1) && r.motion == r.format
        && recipeInt(r.hotX, 0, 17) && recipeInt(r.hotY, 0, 17);
    }
    match /expertRecipeRequests/{uid}/slots/{slot} {
      allow get: if verifiedAccess() && owner(uid)
        && slot in ['1','2','3','4','5','6','7','8','9','10'];
      allow create: if writesAllowed() && owner(uid) && expertRecipeQueueEnabled(uid)
        && nativeV2RecipeWriterIsOpen(uid)
        && slot in ['1','2','3','4','5','6','7','8','9','10']
        && validExpertRecipeRequest(request.resource.data, uid);
      // Only the trusted worker may update or remove queue records.
      allow list, update, delete: if false;
    }

