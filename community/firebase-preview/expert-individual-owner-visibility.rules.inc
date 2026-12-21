    // Reviewed Preview overlay only. Do not deploy independently of validated
    // original public GET/catalog/rating rules that deny hidden canonical rows.
    function expertOwnerVisibilityPolicy() {
      let config = get(/databases/$(database)/documents/config/expertRecipeQueue).data;
      return config.enabled == true && config.get('individualVisibilityEnabled', false) == true
        && config.pilotUids is list && config.pilotUids.size() > 0
        && config.pilotUids.size() <= 10 && request.auth.uid in config.pilotUids;
    }

    function expertOwnerVisibilityRow(id) {
      return verifiedAccess() && id.matches('^[a-f0-9]{64}$')
        && nativeExpertOwner(resource.data)
        && resource.data.status == 'published'
        && resource.data.sha256 is string && resource.data.sha256.matches('^[a-f0-9]{64}$')
        && resource.data.get('publicationVisibility', 'visible') in ['visible','hidden']
        && expertOwnerVisibilityPolicy();
    }

    match /expertV2PublicMedia/{id} {
      // Only an authenticated verified owner may read the exact hidden row.
      // Existing erasure-only list/delete remain separately scoped and unchanged.
      allow get: if expertOwnerVisibilityRow(id);
      // Mutations run in the trusted server transaction that also commits
      // the Gallery wake. Do not grant the old separate client update here.
    }
