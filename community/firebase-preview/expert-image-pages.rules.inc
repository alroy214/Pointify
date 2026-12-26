// Review-only fragment. Insert inside match /databases/{database}/documents.
// Both shared gates and a trusted current revision receipt are required; absent defaults deny.
// No SDK/client may create, change, enumerate, or read the private receipts.
function expertImagePageKey(key) {
  return key is string && key.matches('^[a-f0-9]{32,64}$');
}
function expertImagePageIdAt(ids, index) {
  return ids.size() <= index || (ids[index] is string && ids[index].matches('^[a-f0-9]{64}$'));
}
function expertImagePageIds(ids) {
  return ids is list && ids.size() <= 25 && ids.toSet().size() == ids.size()
    && expertImagePageIdAt(ids, 0)
    && expertImagePageIdAt(ids, 1)
    && expertImagePageIdAt(ids, 2)
    && expertImagePageIdAt(ids, 3)
    && expertImagePageIdAt(ids, 4)
    && expertImagePageIdAt(ids, 5)
    && expertImagePageIdAt(ids, 6)
    && expertImagePageIdAt(ids, 7)
    && expertImagePageIdAt(ids, 8)
    && expertImagePageIdAt(ids, 9)
    && expertImagePageIdAt(ids, 10)
    && expertImagePageIdAt(ids, 11)
    && expertImagePageIdAt(ids, 12)
    && expertImagePageIdAt(ids, 13)
    && expertImagePageIdAt(ids, 14)
    && expertImagePageIdAt(ids, 15)
    && expertImagePageIdAt(ids, 16)
    && expertImagePageIdAt(ids, 17)
    && expertImagePageIdAt(ids, 18)
    && expertImagePageIdAt(ids, 19)
    && expertImagePageIdAt(ids, 20)
    && expertImagePageIdAt(ids, 21)
    && expertImagePageIdAt(ids, 22)
    && expertImagePageIdAt(ids, 23)
    && expertImagePageIdAt(ids, 24);
}
function expertImagePageSuccessor(next, revision) {
  let receipt = get(/databases/$(database)/documents/communityGalleryImagePageReceipts/$(next)).data;
  let page = get(/databases/$(database)/documents/communityGalleryImagePages/$(next)).data;
  return receipt.revision == revision && receipt.page == page && page.ids is list && page.ids.size() > 0;
}
function expertImagePagePayload(page, key, revision) {
  return page is map && page.keys().hasAll(['schema','ids','next'])
    && page.keys().hasOnly(['schema','ids','next']) && page.schema is int && page.schema == 1
    && expertImagePageIds(page.ids) && (key == 'latest' || page.ids.size() > 0)
    && (page.next == null || (page.ids.size() == 25 && expertImagePageKey(page.next)
        && page.next != key && expertImagePageSuccessor(page.next, revision)));
}
function expertImagePageCurrent(page, key) {
  let community = get(/databases/$(database)/documents/config/community).data;
  let gallery = get(/databases/$(database)/documents/config/communityGallery).data;
  let revision = gallery.get('expertImagePageRevision', '');
  let receipt = get(/databases/$(database)/documents/communityGalleryImagePageReceipts/$(key)).data;
  return community.get('enabled', false) == true
    && community.get('publicReadEnabled', false) == true
    && gallery.get('enabled', false) == true
    && revision is string && revision.matches('^[a-f0-9]{64}$')
    && receipt.keys().hasAll(['revision','page']) && receipt.keys().hasOnly(['revision','page'])
    && receipt.revision == revision && receipt.page == page
    && expertImagePagePayload(page, key, revision);
}
match /communityGalleryImagePages/{pageKey} {
  allow get: if (pageKey == 'latest' || expertImagePageKey(pageKey))
    && expertImagePageCurrent(resource.data, pageKey);
  allow list, create, update, delete: if false;
}
match /communityGalleryImagePageReceipts/{pageKey} {
  allow read, write: if false;
}
