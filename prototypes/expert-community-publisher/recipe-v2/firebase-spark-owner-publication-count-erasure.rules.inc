// Candidate-only companion to native intake and exact attributed media rules.
// Never deploy until all publication writers honor the durable operation fence:
// a count cannot be deleted early while any producer can still write for owner.
match /expertV2PublicationCounts/{ownerKey} {
  allow get: if request.auth != null && request.auth.token.email_verified == true
    && ownerKey == hashing.sha256(request.auth.uid).toHexString()
    && nativeExpertCleanupAllowed();
  allow delete: if nativeErasureFreshOwner()
    && ownerKey == hashing.sha256(request.auth.uid).toHexString()
    && nativeExpertCleanupAllowed()
    && resource.data.keys().hasOnly(['active'])
    && resource.data.active is int && resource.data.active >= 0;
  // No list, create or update granted. expertV2QuotaCommunity is untouched.
}
