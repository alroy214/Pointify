// Draft Preview overlay. No client writes, list access, new role, or additional document reads.
function galleryExpertCreditCurrent(id, d) {
  let b = get(/databases/$(database)/documents/communityGalleryExpertAssetBindings/$(id)).data;
  let s = get(/databases/$(database)/documents/expertV2PublicMedia/$(b.sourceId)).data;
  return galleryExpertAssetBindingShape(b) && b.sourceId == d.publicationId
    && s.ownerKey == hashing.sha256(b.ownerUid).toHexString().lower()
    && s.status == 'published' && s.get('publicationVisibility', 'visible') == 'visible'
    && s.publishedAt == b.publishedAt && s.mime == 'image/png' && s.sha256 == d.sha256
    && s.publicArtworkTitle == d.title && s.publicCreatorHandle == d.creator
    && (d.schema == 1 || (s.get('publicArtworkDescription', '') == d.description
        && d.description is string && d.description.size() > 0 && d.description.size() <= 160))
    && s.publicCreditGeneration == b.generation
    && galleryExpertAssetAccountCurrent(b);
}

match /communityGalleryExpertCredits/{id} {
  allow get: if galleryExpertAssetId(id)
    && resource.data.schema is int
    && ((resource.data.schema == 1
        && galleryExpertAssetFields(resource.data, ['schema', 'publicationId', 'sha256', 'title', 'creator']))
      || (resource.data.schema == 2
        && galleryExpertAssetFields(resource.data, ['schema', 'publicationId', 'sha256', 'title', 'creator', 'description'])))
    && galleryExpertAssetId(resource.data.publicationId) && galleryExpertAssetId(resource.data.sha256)
    && resource.data.title is string && resource.data.title.size() > 0 && resource.data.title.size() <= 60
    && resource.data.creator is string && resource.data.creator.matches('^@[a-z]{3,12}_[a-z]{3,12}_[0-9]{4}$')
    && galleryExpertCreditCurrent(id, resource.data);
  allow list, write: if false;
}
