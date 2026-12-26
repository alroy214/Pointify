// REVIEW ONLY: exact-account deletion Firestore Spark pilot. NOT a deployable Rules file.
// Run with node + firebase and @firebase/rules-unit-testing installed against
// a local Firestore emulator on 127.0.0.1:8788. Pass a local reviewed Preview
// rules snapshot as argv[2]; no network project or credential is accepted.
//
// Required before integration: a trusted one-owner migration transaction seals
// both old writers, snapshots consistent revisions, stages/validates every row
// and shared image, removes both opaque legacy snapshots, and activates the seal.
// Failure must never publish a partial migration; no fallback after activation.
// V3 inventory and erasure cleanup/census for these new paths are still missing;
// this pilot intentionally grants no list, create, general edit, or physical delete.
// See #667. No product code, deployed flag or production migration included.
'use strict';
const fs = require('node:fs');
const assert = require('node:assert/strict');
const {createHash} = require('node:crypto');
const {initializeTestEnvironment, assertFails, assertSucceeds} = require('@firebase/rules-unit-testing');
const {doc, getDocFromServer, collection, getDocs, setDoc, deleteDoc,
  runTransaction, serverTimestamp, Bytes} = require('firebase/firestore');

const overlay = `
    function v3DesignSeal(uid) {
      return /databases/$(database)/documents/pointifyPrivateDesignSeals/$(uid);
    }
    function v3DesignPilotPath() {
      return /databases/$(database)/documents/config/privateDesignDeleteV3;
    }
    function v3LegacyWriteAllowed(uid) {
      return !existsAfter(v3DesignSeal(uid));
    }
    function v3LegacyReadAllowed(uid) {
      return !exists(v3DesignSeal(uid))
        || get(v3DesignSeal(uid)).data.get('state', '') == 'seeding';
    }
    function v3SealMatches(uid, generation) {
      let seal = get(v3DesignSeal(uid)).data;
      return get(v3DesignPilotPath()).data.get('enabled', false) == true
        && exact(seal, ['schema','generation','state'])
        && seal.schema == 3 && seal.state == 'active' && seal.generation == generation
        && namedPrivateGeneration(uid, generation)
        && !exists(namedPrivateBackupPath(uid))
        && !exists(/databases/$(database)/documents/pointifyPrivateBackups/$(uid)/snapshots/current);
    }
    function v3DesignKey(value) {
      return value is string && value.matches('^[A-Za-z0-9_-]{1,128}$');
    }
    function v3Row(data) {
      return exact(data, ['generation','state','revision','payload','updatedAt'])
        && data.generation is int && data.state == 'active'
        && data.revision is int && data.revision >= 1
        && data.payload is bytes && data.payload.size() > 0 && data.payload.size() <= 786432
        && data.updatedAt is timestamp;
    }
    function v3Tombstone(data) {
      return exact(data, ['generation','state','revision','operation','updatedAt'])
        && data.generation is int && data.state == 'deleted'
        && data.revision is int && data.revision >= 2
        && data.operation is string
        && data.operation.matches('^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$')
        && data.updatedAt is timestamp;
    }
    match /pointifyPrivateDesignSeals/{uid} {
      allow read, write: if false;
    }
    match /pointifyPrivateDesignsV3/{uid}/profiles/{profile}/designs/{design} {
      allow get: if privateBackupOwner(uid) && nativeErasureOrdinaryReadAllowed(uid)
        && v3DesignKey(profile) && v3DesignKey(design)
        && (v3Row(resource.data) || v3Tombstone(resource.data))
        && v3SealMatches(uid, resource.data.generation);
      allow update: if privateBackupOwner(uid) && nativeErasureOrdinaryWriteAllowed(uid)
        && v3DesignKey(profile) && v3DesignKey(design)
        && v3Row(resource.data) && v3SealMatches(uid, resource.data.generation)
        && v3Tombstone(request.resource.data)
        && request.resource.data.generation == resource.data.generation
        && request.resource.data.revision == resource.data.revision + 1
        && request.resource.data.updatedAt == request.time;
      allow create, list, delete: if false;
    }
`;

assert.ok(process.argv[2], 'Pass the exact reviewed Preview rules snapshot as a local file');
let rules = fs.readFileSync(process.argv[2], 'utf8');
assert.equal(createHash('sha256').update(rules).digest('hex'),
  'f64ec61fbc7061a587efcb748a3e26aafaea011ce507209955eec68e6d946983');
const add = (before, after) => {
  assert.ok(rules.includes(before), before);
  rules = rules.replace(before, () => after);
};
add('    function namedPrivateBackupPath(uid) {', overlay + '\n    function namedPrivateBackupPath(uid) {');
add('allow get: if privateBackupOwner(uid) && namedPrivateLegacyProofAllowed(uid);',
    'allow get: if privateBackupOwner(uid) && namedPrivateLegacyProofAllowed(uid) && v3LegacyReadAllowed(uid);');
add('allow create: if privateBackupOwner(uid) && nativeErasureOrdinaryWriteAllowed(uid)',
    'allow create: if privateBackupOwner(uid) && nativeErasureOrdinaryWriteAllowed(uid) && v3LegacyWriteAllowed(uid)');
add('allow update: if privateBackupOwner(uid) && nativeErasureOrdinaryWriteAllowed(uid)',
    'allow update: if privateBackupOwner(uid) && nativeErasureOrdinaryWriteAllowed(uid) && v3LegacyWriteAllowed(uid)');
add('return privateBackupOwner(uid) && namedPrivateBackupEnabled()\n        && nativeErasureOrdinaryReadAllowed(uid)',
    'return privateBackupOwner(uid) && namedPrivateBackupEnabled() && v3LegacyReadAllowed(uid)\n        && nativeErasureOrdinaryReadAllowed(uid)');
add('return privateBackupOwner(uid) && namedPrivateBackupEnabled()\n        && nativeErasureOrdinaryWriteAllowed(uid)',
    'return privateBackupOwner(uid) && namedPrivateBackupEnabled() && v3LegacyWriteAllowed(uid)\n        && nativeErasureOrdinaryWriteAllowed(uid)');

const uid = 'pilot-owner', generation = 1700000000000;
const prefix = 'pointifyPrivateDesignsV3/' + uid + '/profiles/test-profile/designs/';
const seal = 'pointifyPrivateDesignSeals/' + uid;
const marker = 'communityAccountErasureAccountGenerations/' + uid;
const v2Path = 'pointifyPrivateBackups/' + uid + '/snapshots/named';
const v1Path = 'pointifyPrivateBackups/' + uid + '/snapshots/current';
const flags = 'config/privateDesignDeleteV3';
const operation = 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa';
const erasure = 'communityAccountErasureOperations/' + createHash('sha256').update('pointify-preview-erasure:' + uid).digest('hex');
const payload = Bytes.fromUint8Array(Uint8Array.of(1, 2, 3));
const active = (revision=1) => ({generation,state:'active',revision,payload,updatedAt:serverTimestamp()});
const tomb = (revision=2) => ({generation,state:'deleted',revision,operation,updatedAt:serverTimestamp()});
const v2 = (revision=1) => ({schema:2,revision,payload,updatedAt:serverTimestamp(),accountCreatedAtMs:generation});
const v1 = (revision=1) => ({schema:1,revision,payload,updatedAt:serverTimestamp()});

(async () => {
 const e = await initializeTestEnvironment({projectId:'demo-pointify-v3',firestore:{host:'127.0.0.1',port:8788,rules}});
 const owner = e.authenticatedContext(uid,{email_verified:true}).firestore();
 const unverified = e.authenticatedContext(uid,{email_verified:false}).firestore();
 const other = e.authenticatedContext('pilot-stranger',{email_verified:true}).firestore();
 const anon = e.unauthenticatedContext().firestore();
 const dragon = prefix + 'dragon', cloud = prefix + 'cloud';
 const read = (d,p=dragon) => getDocFromServer(doc(d,p));
 const write = (d,p,v) => setDoc(doc(d,p),v);
 let count = 0;
 const run = async (label, call) => { await call; count++; console.log('PASS ' + label); };
 const admin = (entries,removed=[]) => e.withSecurityRulesDisabled(async x => {
   const d=x.firestore();
   for (const [p,v] of entries) await write(d,p,v);
   for (const p of removed) await deleteDoc(doc(d,p));
 });
 try {
  await e.clearFirestore();
  await admin([['config/privateBackup',{enabled:true,namedProfilesEnabled:true}],
    [marker,{createdAtMs:generation}],[dragon,active()],[cloud,active()]]);
  await run('default off denies exact read',assertFails(read(owner)));
  await run('default off denies mutation',assertFails(write(owner,dragon,tomb())));
  await run('V2 legacy works before seal',assertSucceeds(write(owner,v2Path,v2())));
  await run('V1 legacy works before seal',assertSucceeds(write(owner,v1Path,v1())));
  await admin([[flags,{enabled:true}],[seal,{schema:3,generation,state:'seeding'}]]);
  await run('seeding seals V2 writers',assertFails(write(owner,v2Path,v2(2))));
  await run('seeding seals V1 writers',assertFails(write(owner,v1Path,v1(2))));
  await run('seeding does not expose V3',assertFails(read(owner)));
  await admin([[seal,{schema:3,generation,state:'active'}]]);
  await run('activation denied with legacy payload present',assertFails(read(owner)));
  await admin([], [v2Path,v1Path]);
  await run('owner cannot mint or edit seal',assertFails(write(owner,seal,{schema:3,generation,state:'seeding'})));
  await run('owner cannot read seal',assertFails(read(owner,seal)));
  await run('owner exact row view',assertSucceeds(read(owner)));
  await run('unverified denied',assertFails(read(unverified)));
  await run('other owner denied',assertFails(read(other)));
  await run('anonymous denied',assertFails(read(anon)));
  await run('owner collection listing denied',assertFails(getDocs(collection(owner,prefix.slice(0,-1)))));
  await run('stale revision rejected',assertFails(write(owner,dragon,tomb(1))));
  await run('tombstone cannot retain payload',assertFails(write(owner,dragon,{...tomb(),payload})));
  await run('other account cannot tombstone',assertFails(write(other,dragon,tomb())));
  await run('wrong trusted generation rejected',assertFails(write(owner,dragon,{...tomb(),generation:generation-1})));
  await run('actual transaction committed',assertSucceeds(runTransaction(owner,async tx => {
    const ref=doc(owner,dragon), snap=await tx.get(ref);
    assert.equal(snap.data().revision,1); tx.set(ref,tomb());
  })));
  const data = (await read(owner)).data();
  assert.equal(data.operation,operation); assert.equal(data.generation,generation);
  assert.equal(data.revision,2); assert.equal(data.state,'deleted'); assert.equal('payload' in data,false);
  await run('exact server-only ACK contains no payload',Promise.resolve());
  assert.equal((await read(owner,cloud)).data().state,'active');
  await run('other design preserved',Promise.resolve());
  await run('tombstone cannot become active',assertFails(write(owner,dragon,active(3))));
  await run('ordinary user cannot remove tombstone',assertFails(deleteDoc(doc(owner,dragon))));
  await run('retired V2 cannot recreate',assertFails(write(owner,v2Path,v2())));
  await run('retired V1 cannot recreate',assertFails(write(owner,v1Path,v1())));
  await admin([[erasure,{state:'requested',uid,createdAtMs:generation}]]);
  await run('erasure fences readback',assertFails(read(owner)));
  await run('erasure fences update',assertFails(write(owner,cloud,tomb())));
  await admin([[marker,{createdAtMs:generation+1}]], [erasure]);
  await run('rotated owner generation denies readback',assertFails(read(owner)));
  assert.equal(count,29);
 } finally { await e.cleanup(); }
})().catch(error => { console.error(error); process.exitCode=1; });
