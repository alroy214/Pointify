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
    await db.doc('profiles/'+uid).set({displayName:'Fixture'});
    await assert.rejects(runAdmin(plan),/Close both/);
    assert.equal((await auth.getUser(uid)).disabled,false);
    await db.doc('config/community').set({enabled:false,writesEnabled:false});
    await db.doc('designs/other_1').set({ownerUid:'other',status:'published',rating:1});
    await db.doc('designs/other_1/stars/'+uid).set({});
    const preview=await runAdmin(parseAdminArgs([project,'inspect',uid]));
    assert.equal(preview.executed,false);
    assert.equal(preview.ratings,1);
    assert.deepEqual(await runAdmin(plan),{firestoreCleaned:true,authRemoved:true,executed:true});
    await assert.rejects(auth.getUser(uid),e=>e.code==='auth/user-not-found');
    assert.equal((await db.doc('profiles/'+uid).get()).exists,false);
    assert.equal((await db.doc('designs/other_1').get()).data().rating,0);
    await runAdmin(plan);
    assert.equal((await db.doc('designs/other_1').get()).data().rating,0);
  } finally { await db.terminate(); await deleteApp(app); }
});
