// Pure reference planner for explicit human decisions on disposable snapshots.
// Timestamps must be normalized to exact, lossless revision strings by the adapter.
// No authentication, transaction execution, network access, or automatic penalties.
export function planModeration(snapshot, decision) {
  const {designId, reporterUid, kind, action, reportRevision, targetRevision} = decision;
  const segment = value => typeof value === 'string' && value.length > 0 && !value.includes('/') && value !== '.' && value !== '..';
  if (!segment(designId) || !segment(reporterUid) || !['design','comment'].includes(kind) ||
      !['dismiss','hideDesign','removeComment'].includes(action)) {
    throw new Error('Invalid moderation decision');
  }
  if ((action === 'hideDesign' && kind !== 'design') ||
      (action === 'removeComment' && kind !== 'comment')) throw new Error('Action does not match report');
  const parent = `designs/${designId}`;
  const reportPath = `${parent}/${kind === 'design' ? 'reports' : 'commentReports'}/${reporterUid}`;
  const report = snapshot[reportPath];
  if (!report || typeof reportRevision !== 'string' || !reportRevision ||
      report.createdAt !== reportRevision) throw new Error('Report missing or changed');
  const targetPath = kind === 'design' ? parent : `${parent}/comments/${report.targetUid}`;
  if (kind === 'comment' && !segment(report.targetUid)) throw new Error('Invalid report target');
  const target = snapshot[targetPath];
  const operations = [];
  const preconditions = [{path:reportPath,revision:reportRevision,field:'createdAt'}];
  if (action !== 'dismiss') {
    if (!target || typeof targetRevision !== 'string' || !targetRevision ||
        target.updatedAt !== targetRevision) throw new Error('Target missing or changed; review again');
    preconditions.push({path:targetPath,revision:targetRevision,field:'updatedAt'});
    if (action === 'hideDesign') {
      if (target.status !== 'published') throw new Error('Design is not published');
      operations.push({type:'hideDesign',path:targetPath,expectedStatus:'published'});
    } else {
      operations.push({type:'delete',path:targetPath});
    }
  }
  operations.push({type:'delete',path:reportPath});
  return {preconditions,operations};
}
