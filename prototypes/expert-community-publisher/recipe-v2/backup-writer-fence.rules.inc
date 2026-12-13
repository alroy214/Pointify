// At databases/{database}/documents scope. Conjoin this helper with EVERY
// existing allow create/update/delete branch for the exact backup leaf.
// Do not add a separate allow branch: Firestore combines allows with OR.
function backupAccountCanWrite(uid) {
  let fence = /databases/$(database)/documents/communityVectorAccountVisibility/$(uid);
  return !existsAfter(fence) || getAfter(fence).data.get('state', '') in ['visible', 'hidden'];
}
