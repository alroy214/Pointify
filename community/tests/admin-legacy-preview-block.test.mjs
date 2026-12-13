import {test} from 'node:test';
import assert from 'node:assert/strict';
import {spawnSync} from 'node:child_process';
import {LegacyPreviewDeletionDisabled, parseAdminArgs, runAdmin, PREVIEW} from '../scripts/admin-local-lib.mjs';

const demo='demo-pointify-community', uid='synthetic-target';
const confirm=project=>'CONFIRM:'+project+':'+uid;
const emulator={FIRESTORE_EMULATOR_HOST:'127.0.0.1:8080',FIREBASE_AUTH_EMULATOR_HOST:'127.0.0.1:9099'};

test('confirmed Preview legacy deletion refuses at parser and runner before loading either SDK',async()=>{
  assert.throws(()=>parseAdminArgs([PREVIEW,'delete-account',uid,confirm(PREVIEW)],{}),LegacyPreviewDeletionDisabled);
  let loads=0;
  const loadSdk=async()=>{loads++; throw Error('SDK must not be loaded');};
  await assert.rejects(
    runAdmin({project:PREVIEW,command:'delete-account',uid,emulator:false},{loadSdk}),
    LegacyPreviewDeletionDisabled,
  );
  assert.equal(loads,0);
});

test('actual CLI exits with the specific safe retirement message, not status success',()=>{
  const entry=new URL('../scripts/admin-local.mjs',import.meta.url);
  const result=spawnSync(process.execPath,[entry.pathname,PREVIEW,'delete-account',uid,confirm(PREVIEW)],
    {encoding:'utf8',env:{}});
  assert.equal(result.status,1);
  assert.equal(result.stdout,'');
  assert.match(result.stderr,/Legacy Preview account deletion is disabled/);
  assert.doesNotMatch(result.stderr,/synthetic-target|ERR_MODULE|FirebaseError/);
});

test('Preview inspect remains read-only and never requests Auth',async()=>{
  const audit=[];
  const page={limit(){return this;},async get(){audit.push('read');return {docs:[]};}};
  const db={
    collection(){return page;}, collectionGroup(){return page;},
    doc(){throw Error('inspect writes/reads no control document');},
    async terminate(){audit.push('terminate');},
  };
  const app={};
  const loadSdk=async needsAuth=>{
    assert.equal(needsAuth,false);
    return {
      applicationDefault:()=>null,
      initializeApp: opts=>{assert.equal(opts.projectId,PREVIEW);return app;},
      getFirestore: current=>{assert.equal(current,app);return db;},
      getAuth:()=>{throw Error('inspect does not use Auth');},
      deleteApp: async current=>assert.equal(current,app),
    };
  };
  const result=await runAdmin(parseAdminArgs([PREVIEW,'inspect',uid],{}),{loadSdk});
  assert.deepEqual(result,{ownedDesigns:0,ratings:0,deletePaths:1,executed:false});
  assert.equal(audit.filter(x=>x==='read').length,10);
  assert.equal(audit.at(-1),'terminate');
});

test('demo remains restricted to explicit confirmation and both local emulators; Production is still not a target',()=>{
  const req=[demo,'delete-account',uid,confirm(demo)];
  assert.equal(parseAdminArgs(req,emulator).emulator,true);
  assert.throws(()=>parseAdminArgs(req,{}),/emulator/);
  assert.throws(()=>parseAdminArgs(req.slice(0,3),emulator),/confirmation/);
  assert.throws(()=>parseAdminArgs(['pointify-community','delete-account',uid,'confirmation'],{}),/Usage/);
});
