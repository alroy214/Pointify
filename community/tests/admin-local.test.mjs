import {test} from 'node:test';
import assert from 'node:assert/strict';
import {parseAdminArgs,runAdmin,PREVIEW} from '../scripts/admin-local-lib.mjs';
import {initializeApp,deleteApp} from 'firebase-admin/app';
import {getAuth} from 'firebase-admin/auth';
import {getFirestore} from 'firebase-admin/firestore';

test('admin target and deletion confirmation fail closed',()=>{
  const env={FIRESTORE_EMULATOR_HOST:'127.0.0.1:8080',FIREBASE_AUTH_EMULATOR_HOST:'127.0.0.1:9099'};
  assert.equal(parseAdminArgs([PREVIEW,'inspect','demo'],{}).command,'inspect');
  for(const args of [['pointify-community','inspect','demo'],[PREVIEW,'delete-account','demo'],[PREVIEW,'inspect','a/b']])
    assert.throws(()=>parseAdminArgs(args,{}));
  assert.throws(()=>parseAdminArgs([PREVIEW,'inspect','demo'],env));
  assert.throws(()=>parseAdminArgs(['demo-pointify-community','inspect','demo'],{}));
});
test('executor rejects forged or mutated administrative plans before SDK initialization',async()=>{
  await assert.rejects(runAdmin({project:'pointify-community',command:'delete-account',uid:'demo',emulator:false}),/Unvalidated admin plan/);
  const plan=parseAdminArgs(['demo-pointify-community','inspect','demo']);
  assert.equal(Object.isFrozen(plan),true);
  assert.throws(()=>{plan.project='pointify-community'});
  await assert.rejects(runAdmin({...plan,command:'delete-account'}),/Unvalidated admin plan/);
});
test('local admin deletes verified demo data and Auth identity, never live project',async()=>{
  const project='demo-pointify-community',uid='admin-delete-fixture';
  const plan=parseAdminArgs([project,'delete-account',uid,'CONFIRM:'+project+':'+uid]);
  const app=initializeApp({projectId:project},'admin-fixture');
  const auth=getAuth(app),db=getFirestore(app);
  try {
    await auth.createUser({uid,email:'fixture@pointify-demo.invalid',emailVerified:true});
    await db.doc('config/community').set({enabled:true,writesEnabled:true});
    await db.doc('members/'+uid).set({active:true});
    await db.doc('profiles/'+uid).set({displayName:'Fixture',handle:'fixture'});
    await db.doc('handles/fixture').set({uid});
    await db.doc('handles/other').set({uid:'other'});
    await assert.rejects(runAdmin(plan),/Close both/);
    assert.equal((await auth.getUser(uid)).disabled,false);
    await db.doc('config/community').set({enabled:false,writesEnabled:false});
    await db.doc('designs/other_1').set({ownerUid:'other',status:'published',rating:1});
    await db.doc('designs/other_1/stars/'+uid).set({});
    await db.doc('designs/other_1/reactions/'+uid).set({emoji:'🔥'});
    await db.doc('designs/other_1/reactions/other').set({emoji:'🐙'});
    await db.doc('designs/'+uid+'_1').set({ownerUid:uid,status:'published',rating:0});
    await db.doc('designs/'+uid+'_1/reactions/other').set({emoji:'🐙'});
    const preview=await runAdmin(parseAdminArgs([project,'inspect',uid]));
    assert.equal(preview.executed,false);
    assert.equal(preview.ratings,1);
    assert.deepEqual(await runAdmin(plan),{firestoreCleaned:true,authRemoved:true,executed:true});
    await assert.rejects(auth.getUser(uid),e=>e.code==='auth/user-not-found');
    const hold = (await db.doc('members/'+uid).get()).data();
    assert.equal(hold.active,true);
    assert.ok(hold.accountDeletionHold.toMillis()>Date.now());
    assert.equal((await db.doc('profiles/'+uid).get()).exists,false);
    assert.equal((await db.doc('handles/fixture').get()).exists,false);
    assert.equal((await db.doc('handles/other').get()).exists,true);
    assert.equal((await db.doc('designs/other_1/reactions/'+uid).get()).exists,false);
    assert.equal((await db.doc('designs/other_1/reactions/other').get()).exists,true);
    assert.equal((await db.doc('designs/'+uid+'_1/reactions/other').get()).exists,false);
    assert.equal((await db.doc('designs/other_1').get()).data().rating,0);
    await runAdmin(plan);
    assert.equal((await db.doc('designs/other_1').get()).data().rating,0);
  } finally { await db.terminate(); await deleteApp(app); }
});

import {parseModerationArgs,runModeration} from '../scripts/admin-local-moderation.mjs';
test('local moderation rejects production, malformed targets and forged decisions',async()=>{
  const a=[PREVIEW,'inspect-report','design','demo_1','reporter'];
  assert.equal(parseModerationArgs(a,{}).command,'inspect-report');
  for(const x of [['pointify-community',...a.slice(1)],[...a.slice(0,3),'a/b','r'],[PREVIEW,'moderate','design','d','r','hideDesign','1:2','3:4','wrong']])
    assert.throws(()=>parseModerationArgs(x,{}));
  await assert.rejects(runModeration({project:PREVIEW,command:'moderate'}),/Unvalidated/);
});
test('local moderation requires closure, exact revisions and preserves ratings',async()=>{
  const project='demo-pointify-community',id='moderation_fixture_1',reporter='reporter';
  const app=initializeApp({projectId:project},'moderation-fixture'),db=getFirestore(app);
  const parent=db.doc('designs/'+id),report=parent.collection('reports').doc(reporter),
    comment=parent.collection('comments').doc('author'),cr=parent.collection('commentReports').doc(reporter);
  const inspect=kind=>runModeration(parseModerationArgs([project,'inspect-report',kind,id,reporter]));
  const decide=(kind,action,review)=>{
    const target=action==='dismiss'?'-':review.targetRevision;
    return parseModerationArgs([project,'moderate',kind,id,reporter,action,review.reportRevision,target,
      ['CONFIRM',project,kind,id,reporter,action,review.reportRevision,target].join(':')]);
  };
  try {
    await parent.set({ownerUid:'author',title:'Fixture',status:'published',rating:3});
    await report.set({reason:'spam',details:'fixture'});
    await db.doc('config/community').set({enabled:true,writesEnabled:true});
    const first=await inspect('design');
    await assert.rejects(runModeration(decide('design','hideDesign',first)),/Close both/);
    await db.doc('config/community').set({enabled:false,writesEnabled:false});
    await parent.update({title:'Changed without app timestamp'});
    await assert.rejects(runModeration(decide('design','hideDesign',first)),/Target missing or changed/);
    assert.equal((await report.get()).exists,true);
    const second=await inspect('design');
    await report.update({details:'changed'});
    await assert.rejects(runModeration(decide('design','hideDesign',second)),/Report missing or changed/);
    await comment.set({text:'test'});
    await cr.set({targetUid:'author',reason:'abuse'});
    const c=await inspect('comment');
    await comment.update({text:'new'});
    await assert.rejects(runModeration(decide('comment','removeComment',c)),/Target missing or changed/);
    await runModeration(decide('comment','removeComment',await inspect('comment')));
    assert.equal((await comment.get()).exists,false);
    assert.equal((await cr.get()).exists,false);
    await runModeration(decide('design','hideDesign',await inspect('design')));
    assert.equal((await parent.get()).data().status,'hidden');
    assert.equal((await parent.get()).data().rating,3);
    assert.equal((await report.get()).exists,false);
    await report.set({reason:'other'});
    await runModeration(decide('design','dismiss',await inspect('design')));
    assert.equal((await report.get()).exists,false);
    assert.equal((await parent.get()).data().rating,3);
  } finally { await db.terminate(); await deleteApp(app); }
});
