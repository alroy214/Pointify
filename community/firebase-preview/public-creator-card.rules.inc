// PROTOTYPE: merge into the exact reviewed Preview documents scope only.
// publicCreatorCards/<random-128-bit-alias>: alias, name, designs (one label).
// publicCreatorCardBindings/<alias>: schema, uid, generation, slot, publishedAt,
// and typed marker-presence bits. Never readable by clients.
// config/community.publicCreatorCardsEnabled is absent/false by default.
// No client writes. A trusted, separately reviewed projection prepares both
// docs in one transaction. Existing match paths and helper definitions are
// not replaced by this fragment.

function creatorCardFeatureEnabled() {
  let config = get(/databases/$(database)/documents/config/community).data;
  return config.get('enabled', false) == true
    && config.get('publicReadEnabled', false) == true
    && config.get('publicCreatorCardsEnabled', false) == true;
}

function creatorCardExactFields(data, keys) {
  return data is map && data.keys().hasAll(keys) && data.keys().hasOnly(keys);
}

function creatorCardBindingShape(binding) {
  return creatorCardExactFields(binding,
      ['schema','uid','generation','slot','publishedAt','vectorMarker','ownerMarker'])
    && binding.schema == 1
    && binding.uid is string && binding.uid.matches('^[A-Za-z0-9_-]{1,128}$')
    && binding.generation is int && binding.generation > 0
    && binding.slot in ['1','2','3','4','5','6','7','8','9','10']
    && binding.publishedAt is timestamp && binding.publishedAt <= request.time
    && binding.vectorMarker is bool && binding.ownerMarker is bool;
}

function creatorCardPublicShape(card, alias) {
  return creatorCardExactFields(card, ['alias','name','designs'])
    && card.alias == alias && card.name is string && card.name.size() <= 32
    && card.designs is list && card.designs.size() == 1
    && card.designs[0] is string;
}

function creatorCardMarkerAllows(path, wasPresent) {
  return wasPresent ? get(path).data.get('state', '') == 'visible' : !exists(path);
}

function creatorCardAccountAllows(binding) {
  let uid = binding.uid;
  let erasure = nativeErasureKey(uid).lower();
  let legacyMarker = /databases/$(database)/documents/communityVectorAccountVisibility/$(uid);
  return get(nativeErasureGenerationPath(uid)).data.createdAtMs == binding.generation
    && !exists(nativeErasureOperationPath(erasure))
    && !exists(nativeErasureOperationPath(erasure.upper()))
    && !exists(nativeErasureFencePath(erasure))
    && !exists(nativeErasureFencePath(erasure.upper()))
    && creatorCardMarkerAllows(legacyMarker, binding.vectorMarker)
    && creatorCardMarkerAllows(ownerVectorVisibilityPath(uid), binding.ownerMarker);
}

function creatorCardNameIsCurrent(uid, name) {
  let profile = get(/databases/$(database)/documents/profiles/$(uid)).data;
  let handle = profile.get('handle', '');
  return handle is string
    && handle.matches('^(cosmic|lunar|swift|amber|mint|nova|quiet|solar|pixel|misty|coral|cloud|glow|silver|frost|velvet)_(otter|fox|owl|panda|gecko|moth|comet|mouse|finch|robot|quokka|koala|rabbit|whale|lynx|frog)_[0-9]{4}$')
    && profile.displayName == handle && name == '@' + handle;
}

function creatorCardVectorIsCurrent(binding, label) {
  let id = binding.uid + '_' + binding.slot;
  let design = get(/databases/$(database)/documents/designs/$(id)).data;
  return design.ownerUid == binding.uid && design.slot == binding.slot
    && design.status == 'published' && design.version == 1 && design.hasImage == false
    && design.publishedAt == binding.publishedAt
    && label == 'Pointer ' + binding.slot && design.title == label;
}

function creatorCardCanonical(alias, card) {
  let binding = get(/databases/$(database)/documents/publicCreatorCardBindings/$(alias)).data;
  return creatorCardBindingShape(binding) && creatorCardAccountAllows(binding)
    && creatorCardNameIsCurrent(binding.uid, card.name)
    && creatorCardVectorIsCurrent(binding, card.designs[0]);
}

match /publicCreatorCards/{alias} {
  // This draft's complete combined read would require eleven document accesses.
  // Neither omit an erasure variant nor turn a config flag into an activation.
  // Split the live identity and item reads before connecting the helpers.
  allow get, list, create, update, delete: if false;
}

match /publicCreatorCardBindings/{alias} {
  allow read, write: if false;
}


// Candidate split connector. Leave publicCreatorSplitEnabled unset until
// the complete composed rules, bounded writer and linked Preview are approved.
// Each independent read uses at most ten distinct documents. The lookups are
// deliberately not combined into one GET or substituted for the closed route.
function creatorSplitFeatureEnabled() {
  let config = get(/databases/$(database)/documents/config/community).data;
  return config.get('enabled', false) == true
    && config.get('publicReadEnabled', false) == true
    && config.get('publicCreatorSplitEnabled', false) == true;
}

function creatorSplitOpaque(id) {
  return id is string && id.matches('^[a-f0-9]{32}$');
}

function creatorSplitItems(ids) {
  return ids is list && ids.size() in [1,2] && creatorSplitOpaque(ids[0])
    && (ids.size() == 1 || (creatorSplitOpaque(ids[1]) && ids[0] != ids[1]));
}

function creatorSplitIndexShape(data, alias) {
  return creatorCardExactFields(data, ['alias','name','items']) && data.alias == alias
    && data.name is string && data.name.size() <= 32 && creatorSplitItems(data.items);
}

function creatorSplitIndexBindingShape(binding) {
  return creatorCardExactFields(binding, ['schema','uid','generation','vectorMarker','ownerMarker','items'])
    && binding.schema == 1 && binding.uid is string && binding.uid.matches('^[A-Za-z0-9_-]{1,128}$')
    && binding.generation is int && binding.generation > 0
    && binding.vectorMarker is bool && binding.ownerMarker is bool && creatorSplitItems(binding.items);
}

function creatorSplitIndexIsCurrent(alias, data) {
  let binding = get(/databases/$(database)/documents/publicCreatorIndexBindings/$(alias)).data;
  return creatorSplitIndexBindingShape(binding) && binding.items == data.items
    && creatorCardAccountAllows(binding) && creatorCardNameIsCurrent(binding.uid, data.name);
}

function creatorSplitItemIsCurrent(alias, item, data) {
  let binding = get(/databases/$(database)/documents/publicCreatorIndexBindings/$(alias)/items/$(item)).data;
  return creatorCardExactFields(data, ['id','title']) && data.id == item && data.title is string
    && creatorCardBindingShape(binding) && creatorCardAccountAllows(binding)
    && creatorCardVectorIsCurrent(binding, data.title);
}

match /publicCreatorProfiles/{alias} {
  allow get: if creatorSplitOpaque(alias) && creatorSplitFeatureEnabled()
    && creatorSplitIndexShape(resource.data, alias)
    && creatorSplitIndexIsCurrent(alias, resource.data);
  allow list, create, update, delete: if false;

  match /items/{item} {
    allow get: if creatorSplitOpaque(alias) && creatorSplitOpaque(item)
      && creatorSplitFeatureEnabled() && creatorSplitItemIsCurrent(alias, item, resource.data);
    allow list, create, update, delete: if false;
  }
}

match /publicCreatorIndexBindings/{alias} {
  allow read, write: if false;

  match /items/{item} {
    allow read, write: if false;
  }
}
