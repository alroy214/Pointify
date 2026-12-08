// Trusted local operator tool, never bundled with Android. No live operation in CI.
import {initializeApp, applicationDefault, deleteApp} from 'firebase-admin/app';
import {getFirestore, FieldValue, Timestamp} from 'firebase-admin/firestore';
import {getAuth} from 'firebase-admin/auth';
import {planAccountDeletion} from '../src/account-cleanup-plan.mjs';

export const PREVIEW='pointify-community-preview';
const DEMO='demo-pointify-community';
const segment = x => typeof x==='string' && x.length>0 && x.length<=128 && !x.includes('/') && x!=='.' && x!=='..';
const validatedPlans = new WeakSet();
export function parseAdminArgs(args, env=process.env) {
  const [project,command,uid,confirmation,...rest]=args;
  if(rest.length || ![PREVIEW,DEMO].includes(project) || !['inspect','delete-account'].includes(command) || !segment(uid))
    throw Error('Usage: <preview-or-demo-project> inspect <uid> OR <project> delete-account <uid> CONFIRM:<project>:<uid>');
  const emulator=project===DEMO;
  if(emulator && (env.FIRESTORE_EMULATOR_HOST!=='127.0.0.1:8080' || env.FIREBASE_AUTH_EMULATOR_HOST!=='127.0.0.1:9099'))
    throw Error('Both local emulator endpoints required');
  if(!emulator && (env.FIRESTORE_EMULATOR_HOST || env.FIREBASE_AUTH_EMULATOR_HOST)) throw Error('Refusing mixed live/emulator mode');
  if(command==='inspect' && confirmation!==undefined) throw Error('Unexpected confirmation');
  if(command==='delete-account' && confirmation!=='CONFIRM:'+project+':'+uid) throw Error('Explicit target confirmation required');
  const plan=Object.freeze({project,command,uid,emulator});
  validatedPlans.add(plan);
  return plan;
}
async function snapshot(db) {
  const result={};
  for(const query of ['profiles','designs','handles'].map(x=>db.collection(x)).concat(
    ['blocks','payload','stars','comments','reports','commentReports','reactions'].map(x=>db.collectionGroup(x)))) {
    const page=await query.limit(5001).get();
    for(const item of page.docs) {
      const parts=item.ref.path.split('/');
      if(parts.length!==2 && (parts.length!==4 || (parts[2]==='blocks'?parts[0]!=='profiles':parts[0]!=='designs'))) throw Error('Unknown path');
      result[item.ref.path]=item.data();
    }
    if(Object.keys(result).length>5000) throw Error('Pilot scan limit exceeded; stop and review');
  }
  return result;
}
export async function runAdmin(plan) {
  if (!validatedPlans.has(plan)) throw Error('Unvalidated admin plan');
  // Recheck current environment at execution, not just when the plan was parsed.
  parseAdminArgs([plan.project,plan.command,plan.uid,...(plan.command==='delete-account'?['CONFIRM:'+plan.project+':'+plan.uid]:[])]);
  const app=initializeApp(plan.emulator?{projectId:plan.project}:{projectId:plan.project,credential:applicationDefault()},'pointify-admin');
  const db=getFirestore(app),auth=getAuth(app);
  try {
    const config=db.doc('config/community');
    if(plan.command==='inspect') {
      const result=planAccountDeletion(await snapshot(db),plan.uid);
      return {ownedDesigns:result.hideDesigns.length,ratings:result.ratingChanges.length,deletePaths:result.deletePaths.length,executed:false};
    }
    // Only a deliberate maintenance window. Never toggle the entire service on the user's behalf.
    const requireClosed=async()=>{
      const data=(await config.get()).data();
      if(data?.enabled!==false || data?.writesEnabled!==false) throw Error('Close both community switches before cleanup');
    };
    await requireClosed();
    const {revoke} = planAccountDeletion({},plan.uid);
    const hold = db.doc(revoke.path);
    await hold.set(revoke.value,{merge:true});
    try { await auth.updateUser(plan.uid,{disabled:true}); }
    catch(e) { if(e.code!=='auth/user-not-found') throw e; }
    const work=planAccountDeletion(await snapshot(db),plan.uid);
    for(const path of work.hideDesigns) await db.runTransaction(async tx=>{
      const ref=db.doc(path),current=(await tx.get(ref)).data();
      if(!current) return;
      if(current.ownerUid!==plan.uid) throw Error('Ownership changed');
      if(current.status!=='hidden') tx.update(ref,{status:'hidden',updatedAt:FieldValue.serverTimestamp()});
    });
    for(const change of work.ratingChanges) await db.runTransaction(async tx=>{
      const star=db.doc(change.star),parent=db.doc(change.design);
      const s=await tx.get(star), p=await tx.get(parent);
      if(!s.exists) return;
      const data=p.data();
      if(!data || !['published','hidden'].includes(data.status) || !Number.isSafeInteger(data.rating) || data.rating<1)
        throw Error('Inconsistent parent rating');
      tx.update(parent,{rating:data.rating-1}); tx.delete(star);
    });
    for(const path of work.deletePaths) await db.doc(path).delete();
    await requireClosed();
    const remaining=planAccountDeletion(await snapshot(db),plan.uid);
    if(remaining.hideDesigns.length || remaining.ratingChanges.length ||
      remaining.deletePaths.some(p=>p!=='profiles/'+plan.uid) ||
      (await db.doc('profiles/'+plan.uid).get()).exists) throw Error('Incomplete cleanup; keep access revoked');
    try { await auth.deleteUser(plan.uid); }
    catch(e) { if(e.code!=='auth/user-not-found') throw e; }
    // Previously issued ID tokens can remain valid for an hour after Auth removal.
    await hold.set({accountDeletionHold:Timestamp.fromMillis(Date.now()+60*60*1000)},{merge:true});
    return {firestoreCleaned:true,authRemoved:true,executed:true};
  } finally { await db.terminate(); await deleteApp(app); }
}
