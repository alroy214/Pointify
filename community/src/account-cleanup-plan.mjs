// Offline reference model only. No Firebase SDK, credentials or network access.
// The caller supplies a complete, isolated snapshot of known pilot documents.
// A trusted adapter must block account access before scanning and use
// transactional reads/deletes for each remaining design's star and counter.
export function planAccountDeletion(snapshot, uid) {
  if (typeof uid !== 'string' || !uid || uid.includes('/')) {
    throw new Error('Invalid account UID');
  }
  const entries = Object.entries(snapshot);
  const ownDesigns = new Set(entries.filter(([path, data]) =>
    /^designs\/[^/]+$/.test(path) && data.ownerUid === uid
  ).map(([path]) => path));
  const revoke = {path: `members/${uid}`, value: {accountDeletionHold: true}};
  const deletes = new Set([`profiles/${uid}`]);
  const ratingChanges = [];
  for (const [path, data] of entries) {
    const parts = path.split('/');
    if (parts.length === 4 && parts[0] === 'profiles' && parts[2] === 'blocks'
        && (parts[1] === uid || parts[3] === uid)) {
      deletes.add(path);
    }
    if (parts.length === 2 && parts[0] === 'handles' && data.uid === uid) deletes.add(path);
    if (parts[0] !== 'designs') continue;
    const parent = parts.slice(0, 2).join('/');
    if (ownDesigns.has(parent)) {
      if (parts.length > 2) deletes.add(path);
      continue;
    }
    if (parts.length !== 4) continue;
    if (parts[2] === 'commentReports' && (parts[3] === uid || data.targetUid === uid)) {
      deletes.add(path);
      continue;
    }
    if (parts[3] !== uid) continue;
    if (['comments','reports','reactions'].includes(parts[2])) {
      deletes.add(path);
    } else if (parts[2] === 'stars') {
      const design = snapshot[parent];
      if (!design) {
        // Orphaned reaction: there is no counter to update.
        deletes.add(path);
      } else {
        if (!['published','hidden'].includes(design.status) ||
            !Number.isSafeInteger(design.rating) || design.rating < 1) {
          throw new Error('Inconsistent rating: ' + parent);
        }
        ratingChanges.push({design: parent, star: path, expectedRating: design.rating,
          newRating: design.rating - 1});
      }
    }
  }
  // Descendants first; parent deletion never implies recursive deletion.
  const deletePaths = [...deletes].sort((a,b) =>
    b.split('/').length - a.split('/').length || a.localeCompare(b));
  deletePaths.push(...[...ownDesigns].sort());
  return {revoke, hideDesigns: [...ownDesigns].sort(), ratingChanges,
    deletePaths, removeAuthLast: uid};
}
