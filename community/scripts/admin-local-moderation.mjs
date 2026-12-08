// Local operator only. No automatic penalties, cloud credentials, or Production path.
import {initializeApp,applicationDefault,deleteApp} from 'firebase-admin/app';
import {getFirestore,FieldValue} from 'firebase-admin/firestore';
import {planModeration} from '../src/moderation-plan.mjs';

const PREVIEW='pointify-community-preview',DEMO='demo-pointify-community';
const segment=x=>typeof x==='string' && /^[A-Za-z0-9_-]{1,160}$/.test(x);
const rev=x=>typeof x==='string' && /^-?\d+:\d{1,9}$/.test(x);
const validated=new WeakMap();
export function parseModerationArgs(args,env=process.env) {
  const [project,command,kind,designId,reporterUid,action,reportRevision,targetRevision,confirmation,...rest]=args;
  if(rest.length || ![PREVIEW,DEMO].includes(project) || !['inspect-report','moderate'].includes(command) ||
     !['design','comment'].includes(kind) || !segment(designId) || !segment(reporterUid)) throw Error('Invalid report command');
  const emulator=project===DEMO;
  if(emulator && (env.FIRESTORE_EMULATOR_HOST!=='127.0.0.1:8080' || env.FIREBASE_AUTH_EMULATOR_HOST!=='127.0.0.1:9099')) throw Error('Both local emulator endpoints required');
  if(!emulator && (env.FIRESTORE_EMULATOR_HOST || env.FIREBASE_AUTH_EMULATOR_HOST)) throw Error('Mixed live/emulator mode');
  if(command==='inspect-report' && args.length!==5) throw Error('Unexpected arguments');
  if(command==='moderate' && (args.length!==9 || !['dismiss',kind==='design'?'hideDesign':'removeComment'].includes(action) ||
      !rev(reportRevision) || (action==='dismiss'?targetRevision!=='-':!rev(targetRevision)) ||
      confirmation!==['CONFIRM',project,kind,designId,reporterUid,action,reportRevision,targetRevision].join(':'))) throw Error('Explicit exact review confirmation required');
  const plan=Object.freeze({project,command,kind,designId,reporterUid,action,reportRevision,targetRevision,emulator});
  validated.set(plan,[...args]); return plan;
}
function revision(snap) {
  const t=snap.updateTime;
  if(!snap.exists || !t || !Number.isSafeInteger(t.seconds) || !Number.isInteger(t.nanoseconds) ||
    t.nanoseconds<0 || t.nanoseconds>999999999) throw Error('Missing exact document revision');
  return t.seconds+':'+t.nanoseconds;
}
export async function runModeration(plan) {
  const args=validated.get(plan);
  if(!args) throw Error('Unvalidated moderation plan');
  parseModerationArgs(args);
  const app=initializeApp(plan.emulator?{projectId:plan.project}:{projectId:plan.project,credential:applicationDefault()},'pointify-moderation');
  const db=getFirestore(app);
  try {
    const parent='designs/'+plan.designId;
    const reportPath=parent+'/'+(plan.kind==='design'?'reports':'commentReports')+'/'+plan.reporterUid;
    return await db.runTransaction(async tx=>{
      if(plan.command==='moderate') {
        const config=(await tx.get(db.doc('config/community'))).data();
        if(config?.enabled!==false || config?.writesEnabled!==false) throw Error('Close both community switches before moderation');
      }
      const report=await tx.get(db.doc(reportPath));
      if(!report.exists) throw Error('Report missing or changed');
      const data=report.data();
      if(plan.kind==='comment' && !segment(data.targetUid)) throw Error('Invalid comment target');
      const targetPath=plan.kind==='design'?parent:parent+'/comments/'+data.targetUid;
      const target=await tx.get(db.doc(targetPath));
      const reportRev=revision(report), targetRev=target.exists?revision(target):null;
      if(plan.command==='inspect-report') {
        // Private local review only. Do not paste report/target contents into public issues.
        const t=target.data();
        return {executed:false,project:plan.project,kind:plan.kind,designId:plan.designId,reporterUid:plan.reporterUid,
          reportRevision:reportRev,targetRevision:targetRev,report:{reason:data.reason,details:data.details,targetUid:data.targetUid},
          target:!t?null:plan.kind==='design'?{title:t.title,description:t.description,status:t.status,hasImage:t.hasImage}:{text:t.text}};
      }
      // Bind human review to exact Firestore updateTime, including nanoseconds, even if
      // an administrator changed content without updating application timestamps.
      const snapshot={[reportPath]:{...data,createdAt:reportRev}};
      if(target.exists) snapshot[targetPath]={...target.data(),updatedAt:targetRev};
      const work=planModeration(snapshot,plan);
      for(const op of work.operations) {
        if(op.type==='hideDesign') tx.update(db.doc(op.path),{status:'hidden',updatedAt:FieldValue.serverTimestamp()});
        else if(op.type==='delete') tx.delete(db.doc(op.path));
        else throw Error('Unknown moderation operation');
      }
      return {executed:true,action:plan.action,operations:work.operations.length};
    });
  } finally { try { await db.terminate(); } finally { await deleteApp(app); } }
}
