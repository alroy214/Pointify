// Emulator-only executable reference. Never grant this adapter live administrative credentials.
// Caller must supply a rules-disabled demo emulator context; real operator authentication,
// authorization, audit, verified account deletion requests and production IAM remain separate.
import {collection, collectionGroup, doc, getDoc, getDocs, runTransaction, serverTimestamp, setDoc} from 'firebase/firestore';
import {planModeration} from './moderation-plan.mjs';
import {planAccountDeletion} from './account-cleanup-plan.mjs';

const DEMO = 'demo-pointify-community';
function requireDemo(db) {
  if (db.app.options.projectId !== DEMO) throw new Error('Administrative rehearsal restricted to demo project');
}
const segment = value => typeof value === 'string' && value.length > 0 && !value.includes('/') && value !== '.' && value !== '..';
export function revision(value) {
  if (!value || !Number.isSafeInteger(value.seconds) || !Number.isInteger(value.nanoseconds) ||
      value.nanoseconds < 0 || value.nanoseconds > 999999999) throw new Error('Invalid timestamp revision');
  return value.seconds + ':' + value.nanoseconds;
}
function normalize(data) {
  if (!data) return undefined;
  const result = {...data};
  for (const field of ['createdAt','updatedAt']) if (field in result) result[field]=revision(result[field]);
  return result;
}
export async function executeModerationRehearsal(db, decision) {
  requireDemo(db);
  if (!segment(decision.designId) || !segment(decision.reporterUid) || !['design','comment'].includes(decision.kind)) {
    throw new Error('Invalid report identity');
  }
  const parent = 'designs/' + decision.designId;
  const reportPath = parent + '/' + (decision.kind === 'design' ? 'reports' : 'commentReports') + '/' + decision.reporterUid;
  return runTransaction(db, async tx => {
    const report = (await tx.get(doc(db,reportPath))).data();
    const snapshot = {[reportPath]:normalize(report)};
    if (report && decision.action !== 'dismiss') {
      if (decision.kind === 'comment' && !segment(report.targetUid)) throw new Error('Invalid report target');
      const targetPath = decision.kind === 'design' ? parent : parent+'/comments/'+report.targetUid;
      snapshot[targetPath] = normalize((await tx.get(doc(db,targetPath))).data());
    }
    const plan = planModeration(snapshot,decision);
    for (const operation of plan.operations) {
      const target = doc(db,operation.path);
      if (operation.type === 'hideDesign') tx.update(target,{status:'hidden',updatedAt:serverTimestamp()});
      else if (operation.type === 'delete') tx.delete(target);
      else throw new Error('Unknown moderator operation');
    }
    return plan;
  });
}

async function scanDemo(db) {
  const snapshot = {};
  for (const name of ['profiles','designs','handles']) {
    for (const item of (await getDocs(collection(db,name))).docs) snapshot[item.ref.path]=item.data();
  }
  for (const name of ['blocks','payload','stars','comments','reports','commentReports','reactions']) {
    for (const item of (await getDocs(collectionGroup(db,name))).docs) {
      const parts=item.ref.path.split('/');
      if (parts.length!==4 || (name==='blocks' ? parts[0]!=='profiles' : parts[0]!=='designs')) {
        throw new Error('Unexpected nested path');
      }
      snapshot[item.ref.path]=item.data();
    }
  }
  return snapshot;
}
export async function executeAccountDeletionRehearsal(db, uid) {
  requireDemo(db);
  if (!segment(uid)) throw new Error('Invalid account UID');
  // Deliberately freeze the entire disposable demo, not a production procedure.
  await setDoc(doc(db,'config/community'),{enabled:false,writesEnabled:false});
  const {revoke} = planAccountDeletion({},uid);
  await setDoc(doc(db,revoke.path),revoke.value,{merge:true});
  const plan=planAccountDeletion(await scanDemo(db),uid);
  for (const path of plan.hideDesigns) await runTransaction(db,async tx=>{
    const ref=doc(db,path), current=(await tx.get(ref)).data();
    if (!current) return;
    if (current.ownerUid!==uid) throw new Error('Ownership changed');
    if (current.status!=='hidden') tx.update(ref,{status:'hidden',updatedAt:serverTimestamp()});
  });
  for (const change of plan.ratingChanges) await runTransaction(db,async tx=>{
    const starRef=doc(db,change.star), parentRef=doc(db,change.design);
    const star=await tx.get(starRef), parent=await tx.get(parentRef);
    if (!star.exists()) return;
    if (!parent.exists()) throw new Error('Parent missing; rescan required');
    const current=parent.data();
    if (!['published','hidden'].includes(current.status) || !Number.isSafeInteger(current.rating) || current.rating<1) throw new Error('Invalid rating');
    tx.update(parentRef,{rating:current.rating-1});
    tx.delete(starRef);
  });
  for (const path of plan.deletePaths) await runTransaction(db,async tx=>{
    const ref=doc(db,path), current=await tx.get(ref);
    if (current.exists()) tx.delete(ref);
  });
  const remaining=planAccountDeletion(await scanDemo(db),uid);
  if (remaining.hideDesigns.length || remaining.ratingChanges.length ||
      remaining.deletePaths.some(path=>path!=='profiles/'+uid) ||
      (await getDoc(doc(db,'profiles',uid))).exists()) throw new Error('Incomplete cleanup; keep account disabled');
  // Auth emulator integration is deliberately absent. Return the next required
  // step; never claim an Auth account was deleted by this Firestore rehearsal.
  return {firestoreCleaned:true, authRemovalPending:uid};
}
