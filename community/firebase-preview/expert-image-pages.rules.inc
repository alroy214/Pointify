// Add only to reviewed Pointify Preview rules after the direct gallery fragment.
function expertPageId(id) {
  return id is string && id.matches('^[a-f0-9]{32,64}$');
}

function expertPageAssetAt(ids, i) {
  return ids.size() <= i || galleryExpertAssetId(ids[i]);
}

function expertPageAssets(ids) {
  return ids is list && ids.size() <= 25 && ids.toSet().size() == ids.size()
    && expertPageAssetAt(ids, 0)
    && expertPageAssetAt(ids, 1)
    && expertPageAssetAt(ids, 2)
    && expertPageAssetAt(ids, 3)
    && expertPageAssetAt(ids, 4)
    && expertPageAssetAt(ids, 5)
    && expertPageAssetAt(ids, 6)
    && expertPageAssetAt(ids, 7)
    && expertPageAssetAt(ids, 8)
    && expertPageAssetAt(ids, 9)
    && expertPageAssetAt(ids, 10)
    && expertPageAssetAt(ids, 11)
    && expertPageAssetAt(ids, 12)
    && expertPageAssetAt(ids, 13)
    && expertPageAssetAt(ids, 14)
    && expertPageAssetAt(ids, 15)
    && expertPageAssetAt(ids, 16)
    && expertPageAssetAt(ids, 17)
    && expertPageAssetAt(ids, 18)
    && expertPageAssetAt(ids, 19)
    && expertPageAssetAt(ids, 20)
    && expertPageAssetAt(ids, 21)
    && expertPageAssetAt(ids, 22)
    && expertPageAssetAt(ids, 23)
    && expertPageAssetAt(ids, 24);
}

function expertPageOpen() {
  return galleryLive()
    && get(/databases/$(database)/documents/config/communityGallery)
      .data.get('expertImagePagingEnabled', false) == true;
}

function expertPageActive(page, data) {
  let state = get(/databases/$(database)/documents/communityGalleryPrivateState/expertImages).data;
  return state.keys().hasOnly(['schema','assets','pages'])
    && state.keys().hasAll(['schema','assets','pages'])
    && state.schema is int && state.schema == 1
    && state.pages is list && state.pages.size() <= 9
    && state.assets is list && state.assets.size() <= 250
    && (page == 'latest' || (expertPageId(page) && page in state.pages))
    && data.ids.toSet().difference(state.assets.toSet()).size() == 0
    && (data.next == null
      || (expertPageId(data.next) && data.next != page && data.next in state.pages
        && data.ids.size() == 25));
}

function expertPageShape(page, data) {
  return data.keys().hasOnly(['schema','ids','next'])
    && data.keys().hasAll(['schema','ids','next'])
    && data.schema is int && data.schema == 1
    && expertPageAssets(data.ids)
    && (page == 'latest' || data.ids.size() > 0)
    && expertPageActive(page, data);
}

match /communityGalleryImagePages/{page} {
  allow get: if (page == 'latest' || expertPageId(page))
    && expertPageOpen() && expertPageShape(page, resource.data);
  allow list, write: if false;
}

match /communityGalleryPrivateState/expertImages {
  allow read, write: if false;
}
