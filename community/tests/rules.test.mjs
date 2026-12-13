import { test, before, after } from 'node:test';
import { executeModerationRehearsal, executeAccountDeletionRehearsal, revision } from '../src/admin-rehearsal.mjs';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { initializeTestEnvironment, assertSucceeds, assertFails } from '@firebase/rules-unit-testing';
import { doc, setDoc, updateDoc, getDoc, getDocs, collection, query, where, limit, serverTimestamp, Bytes, deleteDoc, writeBatch, increment, orderBy, Timestamp } from 'firebase/firestore';

let env;
const db = (uid, claims = {email_verified:true}) => env.authenticatedContext(uid, claims).firestore();
const ptr = {shape:'Arrow',fill:-1,outline:-16777216,size:28,stroke:1.5,opacity:1,x:.16,y:.12};
const draft = (uid,slot='1',hasImage=false) => ({ownerUid:uid,slot,title:'Pointer '+slot,description:'',category:'classic',version:1,pointer:ptr,hasImage,status:'draft',rating:0,createdAt:serverTimestamp(),updatedAt:serverTimestamp()});
before(async () => {
  env = await initializeTestEnvironment({projectId:'demo-pointify-community',firestore:{rules:readFileSync('firestore.rules','utf8')}});
  await env.clearFirestore();
  await env.withSecurityRulesDisabled(async ctx => {
    const admin=ctx.firestore();
    await setDoc(doc(admin,'config/community'),{enabled:true,writesEnabled:true});
  });
});
after(async () => { await env?.cleanup(); });

test('ownership, bounded schema, publication and interactions', async () => {
  const a=db('alice'), b=db('bob'), stranger=db('mallory',{email_verified:false});
  const path='designs/alice_1';
  await assertFails(setDoc(doc(stranger,'members/mallory'),{accountDeletionHold:false}));
  await assertFails(setDoc(doc(stranger,'designs/mallory_1'),draft('mallory')));
  await assertFails(setDoc(doc(a,'config/community'),{enabled:false}));
  await assertFails(setDoc(doc(b,path),draft('alice')));
  await assertFails(setDoc(doc(a,'designs/alice_11'),draft('alice','11')));
  await assertFails(setDoc(doc(a,path),{...draft('alice'),title:'my private local name'}));
  await assertFails(setDoc(doc(a,path),{...draft('alice'),description:'free text'}));
  await assertFails(setDoc(doc(a,path),{...draft('alice'),title:'Pointer 2'}));
  await assertFails(setDoc(doc(a,path),{...draft('alice'),stars:99999}));
  await assertFails(setDoc(doc(a,path),{...draft('alice'),rating:1}));
  await assertFails(setDoc(doc(a,path),{...draft('alice'),pointer:{...ptr,size:'28'}}));
  await assertFails(setDoc(doc(a,path),{...draft('alice'),pointer:{...ptr,fill:0}}));
  await assertFails(setDoc(doc(a,path),{...draft('alice'),pointer:{...ptr,shape:'hidden'}}));
  await assertFails(setDoc(doc(a,path),draft('alice','1',true)));
  await assertSucceeds(setDoc(doc(a,path),draft('alice')));
  await assertFails(updateDoc(doc(a,path),{title:'free text',updatedAt:serverTimestamp()}));
  await assertFails(updateDoc(doc(a,path),{description:'free text',updatedAt:serverTimestamp()}));
  await assertFails(updateDoc(doc(a,path),{hasImage:true,updatedAt:serverTimestamp()}));
  await assertFails(getDoc(doc(b,path)));
  const image=doc(a,path,'payload','icon');
  await assertFails(setDoc(image,{png:Bytes.fromUint8Array(new Uint8Array([1,2,3]))}));
  await assertFails(getDoc(doc(b,path,'payload','icon')));
  await assertSucceeds(updateDoc(doc(a,path),{status:'published',updatedAt:serverTimestamp()}));
  await assertSucceeds(getDoc(doc(b,path)));
  await assertFails(getDoc(doc(b,path,'payload','icon')));
  await assertFails(getDoc(doc(stranger,path)));
  await assertFails(getDocs(collection(b,'designs')));
  await assertSucceeds(getDocs(query(collection(b,'designs'),where('status','==','published'),limit(20))));
  await assertFails(updateDoc(doc(b,path),{title:'Hijacked',updatedAt:serverTimestamp()}));
  await assertFails(updateDoc(doc(a,path),{title:'Changed',updatedAt:serverTimestamp()}));
  await assertFails(setDoc(image,{png:Bytes.fromUint8Array(new Uint8Array([4]))}));
  const star=doc(b,path,'stars','bob');
  await assertFails(setDoc(doc(a,path,'stars','alice'),{createdAt:serverTimestamp()}));
  const vote = async (client, uid, delta) => {
    const batch=writeBatch(client);
    const target=doc(client,path,'stars',uid);
    if(delta===1) batch.set(target,{createdAt:serverTimestamp()});
    else batch.delete(target);
    batch.update(doc(client,path),{rating:increment(delta)});
    return batch.commit();
  };
  await assertFails(setDoc(star,{createdAt:serverTimestamp()}));
  await assertFails(updateDoc(doc(b,path),{rating:1}));
  await assertSucceeds(vote(a,'alice',1));
  assert.equal((await getDoc(doc(a,path))).data().rating,1);
  await assertFails(vote(a,'alice',1));
  await assertSucceeds(vote(a,'alice',-1));
  assert.equal((await getDoc(doc(a,path))).data().rating,0);
  await assertFails(vote(a,'alice',-1));
  await assertFails(vote(b,'alice',1));
  await assertSucceeds(vote(b,'bob',1));
  assert.equal((await getDoc(doc(b,path))).data().rating,1);
  await assertFails(vote(b,'bob',1));
  await assertFails(deleteDoc(star));
  await assertFails(updateDoc(doc(b,path),{rating:0}));
  await assertSucceeds(vote(b,'bob',-1));
  assert.equal((await getDoc(doc(b,path))).data().rating,0);
  await assertFails(vote(b,'bob',-1));
  await assertSucceeds(vote(b,'bob',1));
  await assertSucceeds(getDocs(query(collection(b,'designs'),where('status','==','published'),orderBy('rating','desc'),orderBy('createdAt','desc'),limit(20))));
  await assertFails(getDocs(collection(a,path,'stars')));
  await assertFails(setDoc(doc(b,path,'comments','alice'),{text:'Forged',updatedAt:serverTimestamp()}));
  await assertFails(setDoc(doc(b,path,'comments','bob'),{text:'Nice',updatedAt:serverTimestamp()}));
  await assertSucceeds(setDoc(doc(b,path,'reactions','bob'),{emoji:'🐙',updatedAt:serverTimestamp()}));
  await assertFails(setDoc(doc(b,path,'reactions','bob'),{emoji:'free text',updatedAt:serverTimestamp()}));
  await assertFails(setDoc(doc(b,path,'reactions','alice'),{emoji:'🔥',updatedAt:serverTimestamp()}));
  await assertSucceeds(setDoc(doc(b,path,'reactions','bob'),{emoji:'🔥',updatedAt:serverTimestamp()}));
  await assertSucceeds(deleteDoc(doc(b,path,'reactions','bob')));
  await assertFails(setDoc(doc(b,path,'comments','bob'),{text:'x'.repeat(501),updatedAt:serverTimestamp()}));
  await assertFails(setDoc(doc(b,path,'reports','bob'),{reason:'spam',details:'free text',createdAt:serverTimestamp()}));
  await assertSucceeds(setDoc(doc(b,path,'reports','bob'),{reason:'spam',details:'',createdAt:serverTimestamp()}));
  await assertFails(getDoc(doc(a,path,'reports','bob')));
  await assertSucceeds(updateDoc(doc(a,path),{status:'hidden',updatedAt:serverTimestamp()}));
  await assertFails(getDoc(doc(b,path)));
  await assertFails(getDoc(doc(b,path,'payload','icon')));
  await assertFails(getDocs(query(collection(b,path,'comments'),limit(20))));
  await assertFails(updateDoc(doc(a,path),{status:'published',updatedAt:serverTimestamp()}));
  await assertFails(deleteDoc(star)); // Hidden design requires trusted cleanup.
  await assertFails(deleteDoc(doc(a,path)));
  await env.withSecurityRulesDisabled(ctx => updateDoc(doc(ctx.firestore(),'config/community'),{enabled:false}));
  await assertFails(getDoc(doc(a,path)));
  await assertFails(setDoc(doc(a,'designs/alice_2'),draft('alice','2')));
  assert.ok(true);
});

test('atomic handle cleanup, anonymous access and bounded gallery queries', async () => {
  const a=db('alice'), b=db('bob');
  const anonymous=env.unauthenticatedContext().firestore();
  await env.withSecurityRulesDisabled(async ctx => {
    const admin=ctx.firestore();
    await setDoc(doc(admin,'config/community'),{enabled:true,writesEnabled:true});
  });
  const path='designs/alice_2';
  await assertSucceeds(setDoc(doc(a,path),draft('alice','2')));
  await assertSucceeds(updateDoc(doc(a,path),{status:'published',updatedAt:serverTimestamp()}));
  await assertFails(getDoc(doc(anonymous,path)));
  await assertFails(getDocs(query(collection(anonymous,'designs'),where('status','==','published'),limit(20))));
  await assertFails(getDocs(query(collection(b,'designs'),where('status','==','published'),limit(21))));
  await assertSucceeds(getDocs(query(collection(b,'designs'),where('status','==','published'),limit(20))));
  await assertFails(setDoc(doc(b,'profiles/alice'),{displayName:'Impersonation',bio:'',updatedAt:serverTimestamp()}));
  const profile = {displayName:'cosmic_otter_0042',handle:'cosmic_otter_0042',doodle:0,avatarPointer:null,updatedAt:serverTimestamp()};
  const claim = writeBatch(b);
  claim.set(doc(b,'profiles/bob'),profile);
  claim.set(doc(b,'handles/cosmic_otter_0042'),{uid:'bob'});
  await assertSucceeds(claim.commit());
  const duplicate = writeBatch(a);
  duplicate.set(doc(a,'profiles/alice'),{...profile,displayName:'Alice'});
  duplicate.set(doc(a,'handles/cosmic_otter_0042'),{uid:'alice'});
  await assertFails(duplicate.commit());
  await assertFails(setDoc(doc(b,'profiles/bob'),{displayName:'Bob',bio:'',email:'private@example.invalid',updatedAt:serverTimestamp()}));
  await assertSucceeds(getDoc(doc(a,'profiles/bob')));
  await assertFails(getDocs(collection(a,'profiles')));
  await assertSucceeds(getDoc(doc(b,path)));
  await assertFails(setDoc(doc(b,'profiles/bob'),{displayName:'Bob',bio:'changed',updatedAt:serverTimestamp()}));
  // Releasing a claimed handle and removing its profile must be atomic.
  const release = writeBatch(b);
  release.delete(doc(b,'profiles/bob'));
  release.delete(doc(b,'handles/cosmic_otter_0042'));
  await assertSucceeds(release.commit());
  await assertFails(getDoc(doc(anonymous,'profiles/alice')));
});

test('concurrent and adversarial star writes preserve the published rating', async () => {
  await env.withSecurityRulesDisabled(async ctx => {
    const admin = ctx.firestore();
    await setDoc(doc(admin, 'config/community'), {enabled:true,writesEnabled:true});
  });
  const a = db('alice'), b = db('bob'), c = db('charlie');
  const path = 'designs/alice_3';
  await assertSucceeds(setDoc(doc(a,path),draft('alice','3')));
  await assertSucceeds(updateDoc(doc(a,path),{status:'published',updatedAt:serverTimestamp()}));
  const vote = (client, uid, delta, counterDelta = delta) => {
    const batch = writeBatch(client);
    const star = doc(client,path,'stars',uid);
    if (delta === 1) batch.set(star,{createdAt:serverTimestamp()});
    else batch.delete(star);
    batch.update(doc(client,path),{rating:increment(counterDelta)});
    return batch.commit();
  };
  const assertRating = async expected => {
    assert.equal((await getDoc(doc(a,path))).data().rating,expected);
  };
  await assertFails(vote(b,'bob',1,2));
  await assertRating(0);
  await Promise.all([
    assertSucceeds(vote(b,'bob',1)),
    assertSucceeds(vote(c,'charlie',1))
  ]);
  await assertRating(2);
  await assertFails(vote(b,'bob',-1,-2));
  await assertRating(2);
  await Promise.all([
    assertSucceeds(vote(b,'bob',-1)),
    assertSucceeds(vote(c,'charlie',-1))
  ]);
  await assertRating(0);

  // Independent clients with the same authenticated UID may race.
  const b2 = db('bob');
  const duplicate = await Promise.allSettled([vote(b,'bob',1),vote(b2,'bob',1)]);
  assert.equal(duplicate.filter(result => result.status === 'fulfilled').length,1);
  for (const result of duplicate.filter(result => result.status === 'rejected')) {
    assert.equal(result.reason.code,'permission-denied');
  }
  await assertRating(1);
  assert.equal((await getDoc(doc(b,path,'stars','bob'))).exists(),true);
  const removal = await Promise.allSettled([vote(b,'bob',-1),vote(b2,'bob',-1)]);
  assert.equal(removal.filter(result => result.status === 'fulfilled').length,1);
  for (const result of removal.filter(result => result.status === 'rejected')) {
    assert.equal(result.reason.code,'permission-denied');
  }
  await assertRating(0);
  assert.equal((await getDoc(doc(b,path,'stars','bob'))).exists(),false);
});

test('private creator ignores and comment reports enforce ownership and visibility', async () => {
  await env.withSecurityRulesDisabled(async ctx => {
    const admin = ctx.firestore();
    await setDoc(doc(admin,'config/community'),{enabled:true,writesEnabled:true});
    await setDoc(doc(admin,'profiles/alice'),{displayName:'Alice'});
  });
  const a = db('alice'), b = db('bob'), c = db('charlie');
  const block = doc(b,'profiles/bob/blocks/alice');
  await assertSucceeds(setDoc(block,{createdAt:serverTimestamp()}));
  await assertSucceeds(getDoc(block));
  await assertFails(getDoc(doc(a,'profiles/bob/blocks/alice')));
  await assertFails(getDocs(collection(b,'profiles/bob/blocks')));
  await assertSucceeds(getDocs(query(collection(b,'profiles/bob/blocks'),limit(20))));
  await assertFails(setDoc(doc(a,'profiles/bob/blocks/charlie'),{createdAt:serverTimestamp()}));
  await assertFails(setDoc(doc(b,'profiles/bob/blocks/bob'),{createdAt:serverTimestamp()}));
  await assertFails(setDoc(doc(b,'profiles/bob/blocks/missing'),{createdAt:serverTimestamp()}));
  await assertFails(setDoc(block,{createdAt:serverTimestamp(),privateNote:'x'}));
  const path = 'designs/alice_4';
  await assertSucceeds(setDoc(doc(a,path),draft('alice','4')));
  await assertSucceeds(updateDoc(doc(a,path),{status:'published',updatedAt:serverTimestamp()}));
  // Ignore does not change access to published content at the rules layer.
  await assertSucceeds(getDoc(doc(b,path)));
  await assertFails(setDoc(doc(c,path,'comments','charlie'),{text:'Comment',updatedAt:serverTimestamp()}));
  await assertSucceeds(setDoc(doc(c,path,'reactions','charlie'),{emoji:'🎨',updatedAt:serverTimestamp()}));
  await assertFails(setDoc(doc(b,path,'commentReports','bob'),{
    targetUid:'charlie',reason:'abuse',details:'',createdAt:serverTimestamp()
  }));
  await assertSucceeds(getDocs(query(collection(b,path,'reactions'),limit(20))));
  await assertFails(getDoc(doc(db('bob',{email_verified:false}),'profiles/bob/blocks/alice')));
  await assertSucceeds(deleteDoc(block));
});


test('verified identities participate without approval and trusted cleanup can still stop access', async () => {
  const path = 'designs/alice_5';
  const a = db('alice'), b = db('bob');
  const setLegacyRecord = (data) => env.withSecurityRulesDisabled(ctx =>
    setDoc(doc(ctx.firestore(),'members/bob'),data));
  await env.withSecurityRulesDisabled(async ctx => {
    const admin=ctx.firestore();
    await setDoc(doc(admin,'config/community'),{enabled:true,writesEnabled:true});
  });
  await assertSucceeds(setDoc(doc(a,path),draft('alice','5')));
  await assertSucceeds(updateDoc(doc(a,path),{status:'published',updatedAt:serverTimestamp()}));
  await assertSucceeds(getDoc(doc(b,path)));
  await assertFails(getDoc(doc(db('bob',{email_verified:false}),path)));
  await assertFails(getDoc(doc(db('bob',{}),path)));
  await assertFails(setDoc(doc(db('bob',{email_verified:false}),'designs/bob_5'),draft('bob','5')));
  await setLegacyRecord({active:false,expiresAt:Timestamp.fromMillis(Date.now()-60000)});
  await assertSucceeds(getDoc(doc(b,path)));
  await assertSucceeds(setDoc(doc(b,'designs/bob_5'),draft('bob','5')));
  for (const accountDeletionHold of [true,Timestamp.fromMillis(Date.now()+60000)]) {
    await setLegacyRecord({accountDeletionHold});
    await assertFails(getDoc(doc(b,path)));
    await assertFails(setDoc(doc(b,'designs/bob_5'),draft('bob','5')));
  }
  await assertFails(setDoc(doc(b,'members/bob'),{accountDeletionHold:false}));
  await setLegacyRecord({accountDeletionHold:Timestamp.fromMillis(Date.now()-60000)});
  await assertSucceeds(getDoc(doc(b,path)));
  await env.withSecurityRulesDisabled(ctx => deleteDoc(doc(ctx.firestore(),'config/community')));
  await assertFails(getDoc(doc(b,path)));
  await assertFails(setDoc(doc(b,'designs/bob_5'),draft('bob','5')));
  // Explicit owner cleanup remains available during shutdown.
  await assertSucceeds(deleteDoc(doc(db('bob',{email_verified:false}),'profiles/bob')));
});

test('read-only mode denies mutation but preserves reads and safety cleanup', async () => {
  const a=db('alice'), b=db('bob');
  const path='designs/alice_6', draftPath='designs/alice_7';
  const config = data => env.withSecurityRulesDisabled(ctx =>
    setDoc(doc(ctx.firestore(),'config/community'),data));
  await config({enabled:true,writesEnabled:true});
  await assertSucceeds(setDoc(doc(a,path),draft('alice','6')));
  await assertSucceeds(updateDoc(doc(a,path),{status:'published',updatedAt:serverTimestamp()}));
  await env.withSecurityRulesDisabled(ctx =>
    setDoc(doc(ctx.firestore(),draftPath),draft('alice','7',true)));
  await env.withSecurityRulesDisabled(ctx => setDoc(doc(ctx.firestore(),path,'comments','bob'),{text:'Legacy',updatedAt:serverTimestamp()}));
  await assertSucceeds(setDoc(doc(b,path,'reactions','bob'),{emoji:'🔥',updatedAt:serverTimestamp()}));
  const vote = () => {
    const batch=writeBatch(b);
    batch.set(doc(b,path,'stars','bob'),{createdAt:serverTimestamp()});
    batch.update(doc(b,path),{rating:increment(1)});
    return batch.commit();
  };
  for(const state of [{enabled:true,writesEnabled:false},{enabled:true},{enabled:true,writesEnabled:'true'}]) {
    await config(state);
    await assertSucceeds(getDoc(doc(b,path)));
    await assertSucceeds(getDocs(query(collection(b,'designs'),where('status','==','published'),limit(20))));
    await assertFails(setDoc(doc(b,'designs/bob_6'),draft('bob','6')));
    await assertFails(updateDoc(doc(a,draftPath),{title:'Frozen edit',updatedAt:serverTimestamp()}));
    await assertFails(setDoc(doc(a,draftPath,'payload','icon'),{png:Bytes.fromUint8Array(new Uint8Array([1]))}));
    await assertFails(setDoc(doc(b,'profiles/bob'),{displayName:'Bob',bio:'',updatedAt:serverTimestamp()}));
    await assertFails(setDoc(doc(b,path,'comments','bob'),{text:'Frozen edit',updatedAt:serverTimestamp()}));
    await assertFails(setDoc(doc(b,path,'reactions','bob'),{emoji:'🎨',updatedAt:serverTimestamp()}));
    await assertFails(setDoc(doc(b,path,'reports','bob'),{reason:'spam',details:'',createdAt:serverTimestamp()}));
    await assertFails(vote());
    await assertFails(updateDoc(doc(b,'config/community'),{writesEnabled:true}));
    assert.equal((await getDoc(doc(b,path))).data().rating,0);
  }
  await assertSucceeds(deleteDoc(doc(b,path,'comments','bob')));
  await assertSucceeds(updateDoc(doc(a,draftPath),{status:'hidden',updatedAt:serverTimestamp()}));
  await config({enabled:true,writesEnabled:true});
  await assertSucceeds(vote());
  await config({enabled:true,writesEnabled:false});
  const unvote=writeBatch(b);
  unvote.delete(doc(b,path,'stars','bob'));
  unvote.update(doc(b,path),{rating:increment(-1)});
  await assertFails(unvote.commit());
  assert.equal((await getDoc(doc(b,path))).data().rating,1);
  await config({enabled:false,writesEnabled:true});
  await assertFails(getDoc(doc(b,path)));
  await assertFails(setDoc(doc(b,'designs/bob_6'),draft('bob','6')));
});


test('only the verified owner can check an empty slot before create', async () => {
  const a=db('alice'), b=db('bob');
  await env.withSecurityRulesDisabled(async ctx => {
    const admin=ctx.firestore();
    await setDoc(doc(admin,'config/community'),{enabled:true,writesEnabled:true});
    await deleteDoc(doc(admin,'designs/alice_10'));
  });
  const path='designs/alice_10';
  assert.equal((await assertSucceeds(getDoc(doc(a,path)))).exists(),false);
  await assertFails(getDoc(doc(b,path)));
  await assertFails(getDoc(doc(a,'designs/alice_11')));
  await assertSucceeds(setDoc(doc(a,path),draft('alice','10')));
  assert.equal((await assertSucceeds(getDoc(doc(a,path)))).exists(),true);
  await assertFails(getDoc(doc(b,path)));
  await env.withSecurityRulesDisabled(ctx => setDoc(doc(ctx.firestore(),'config/community'),{enabled:false,writesEnabled:false}));
  await assertFails(getDoc(doc(a,path)));
});

test('trusted demo moderation applies a reviewed revision atomically and rejects stale decisions', async () => {
  await env.withSecurityRulesDisabled(async ctx=>{
    const admin=ctx.firestore(), parent='designs/moderation_fixture';
    const original=Timestamp.fromMillis(1000), changed=Timestamp.fromMillis(2000);
    await setDoc(doc(admin,parent),{status:'published',rating:3,updatedAt:original});
    const report=doc(admin,parent,'reports','tester');
    await setDoc(report,{createdAt:original,reason:'spam'});
    const decision={designId:'moderation_fixture',reporterUid:'tester',kind:'design',action:'hideDesign',
      reportRevision:revision(original),targetRevision:revision(original)};
    await updateDoc(doc(admin,parent),{updatedAt:changed});
    await assert.rejects(executeModerationRehearsal(admin,decision),/Target missing or changed/);
    assert.equal((await getDoc(report)).exists(),true);
    await executeModerationRehearsal(admin,{...decision,targetRevision:revision(changed)});
    const hidden=(await getDoc(doc(admin,parent))).data();
    assert.equal(hidden.status,'hidden');
    assert.equal(hidden.rating,3);
    assert.equal((await getDoc(report)).exists(),false);
  });
});

test('trusted demo deletion removes known descendants and adjusts remaining ratings only once', async () => {
  await env.withSecurityRulesDisabled(async ctx=>{
    const admin=ctx.firestore(), uid='cleanup_fixture', owned='designs/cleanup_fixture_1', other='designs/other_fixture';
    await setDoc(doc(admin,'profiles',uid),{displayName:'Fixture'});
    await setDoc(doc(admin,owned),{ownerUid:uid,status:'published',rating:0});
    await setDoc(doc(admin,owned,'comments','someone'),{text:'Comment'});
    await setDoc(doc(admin,other),{ownerUid:'other_fixture',status:'published',rating:2});
    await setDoc(doc(admin,other,'stars',uid),{});
    await setDoc(doc(admin,other,'stars','unrelated_fixture'),{});
    await setDoc(doc(admin,other,'comments',uid),{text:'Comment'});
    await setDoc(doc(admin,other,'commentReports','someone'),{targetUid:uid});
    await setDoc(doc(admin,'profiles','someone','blocks',uid),{});
    const result=await executeAccountDeletionRehearsal(admin,uid);
    assert.deepEqual(result,{firestoreCleaned:true,authRemovalPending:uid});
    assert.equal((await getDoc(doc(admin,owned))).exists(),false);
    assert.equal((await getDoc(doc(admin,owned,'comments','someone'))).exists(),false);
    assert.equal((await getDoc(doc(admin,other,'stars',uid))).exists(),false);
    assert.equal((await getDoc(doc(admin,other,'stars','unrelated_fixture'))).exists(),true);
    assert.equal((await getDoc(doc(admin,other))).data().rating,1);
    assert.equal((await getDoc(doc(admin,other,'commentReports','someone'))).exists(),false);
    assert.equal((await getDoc(doc(admin,'profiles','someone','blocks',uid))).exists(),false);
    await executeAccountDeletionRehearsal(admin,uid);
    assert.equal((await getDoc(doc(admin,other))).data().rating,1);
    assert.equal((await getDoc(doc(admin,'members',uid))).data().accountDeletionHold,true);
  });
});

test('public catalog switch is explicit, read-only for guests, and excludes drafts', async () => {
  const a=db('alice'), guest=env.unauthenticatedContext().firestore();
  const config=data=>env.withSecurityRulesDisabled(ctx=>setDoc(doc(ctx.firestore(),'config/community'),data));
  await config({enabled:true,writesEnabled:true,publicReadEnabled:false});
  const id='designs/alice_8';
  await env.withSecurityRulesDisabled(async ctx => {
    const legacy=ctx.firestore();
    await setDoc(doc(legacy,id),{...draft('alice','8',true),status:'published'});
    await setDoc(doc(legacy,id,'payload','icon'),{png:Bytes.fromUint8Array(new Uint8Array([1,2,3]))});
  });
  await assertSucceeds(setDoc(doc(a,'designs/alice_9'),draft('alice','9')));
  await assertFails(getDoc(doc(guest,id)));
  await config({enabled:true,writesEnabled:true,publicReadEnabled:true});
  await assertSucceeds(getDoc(doc(guest,id)));
  await assertSucceeds(getDoc(doc(guest,id,'payload','icon')));
  const unverified = db('unverified',{email_verified:false});
  await assertSucceeds(getDoc(doc(unverified,id)));
  await assertFails(setDoc(doc(unverified,id,'reactions','unverified'),{emoji:'🔥',updatedAt:serverTimestamp()}));
  await assertSucceeds(getDocs(query(collection(guest,'designs'),where('status','==','published'),limit(20))));
  await assertFails(getDoc(doc(guest,'designs/alice_9')));
  await assertFails(getDocs(query(collection(guest,'designs'),limit(20))));
  await assertFails(getDoc(doc(guest,'profiles/alice')));
  await assertFails(getDocs(query(collection(guest,id,'reactions'),limit(20))));
  await assertFails(setDoc(doc(guest,id,'reactions','anonymous'),{emoji:'🔥',updatedAt:serverTimestamp()}));
  await assertFails(getDoc(doc(guest,'members/alice')));
  await config({enabled:false,writesEnabled:false,publicReadEnabled:true});
  await assertFails(getDoc(doc(guest,id)));
});

test('every approved emoji can replace the same reaction on a published design', async () => {
  const alice = db('emoji_alice'), bob = db('emoji_bob');
  await env.withSecurityRulesDisabled(async ctx => {
    const admin = ctx.firestore();
    await setDoc(doc(admin,'config/community'),{enabled:true,writesEnabled:true});
  });
  const design = 'designs/emoji_alice_1';
  await assertSucceeds(setDoc(doc(alice,design),draft('emoji_alice')));
  await assertSucceeds(updateDoc(doc(alice,design),{status:'published',updatedAt:serverTimestamp()}));
  const rules = readFileSync('firestore.rules','utf8');
  const list = rules.match(/function validReaction\(emoji\) \{[^[]*\[([^\]]+)\]/u)[1];
  const approved = [...list.matchAll(/'([^']+)'/gu)].map(match => match[1]);
  assert.equal(approved.length,263);
  assert.equal(new Set(approved).size,263);
  const reaction = doc(bob,design,'reactions','emoji_bob');
  for (const emoji of approved) {
    await assertSucceeds(setDoc(reaction,{emoji,updatedAt:serverTimestamp()}));
  }
  const stored = await getDocs(query(collection(bob,design,'reactions'),limit(20)));
  assert.deepEqual(stored.docs.map(item => [item.id,item.data().emoji]),[['emoji_bob',approved.at(-1)]]);
});

test('handle contention, atomic renames and valid avatar boundaries', async () => {
  const users = ['handle_alice','handle_bob'];
  await env.withSecurityRulesDisabled(async ctx => {
    const admin = ctx.firestore();
    await setDoc(doc(admin,'config/community'),{enabled:true,writesEnabled:true});
  });
  const profile = handle => ({displayName:handle,handle,doodle:0,avatarPointer:null,updatedAt:serverTimestamp()});
  const results = await Promise.allSettled(users.map(uid => {
    const client = db(uid), batch = writeBatch(client);
    batch.set(doc(client,'handles','lunar_owl_0001'),{uid});
    batch.set(doc(client,'profiles',uid),profile('lunar_owl_0001'));
    return batch.commit();
  }));
  assert.equal(results.filter(result => result.status === 'fulfilled').length,1);
  assert.equal(results.find(result => result.status === 'rejected').reason.code,'permission-denied');
  const uid = users[results.findIndex(result => result.status === 'fulfilled')];
  const client = db(uid), ref = doc(client,'profiles',uid), oldClaim = doc(client,'handles','lunar_owl_0001');
  const updated = doc(client,'handles','mint_fox_0002');
  const incomplete = writeBatch(client);
  incomplete.set(updated,{uid});
  incomplete.set(ref,profile('mint_fox_0002'));
  await assertFails(incomplete.commit());
  const rename = writeBatch(client);
  rename.delete(oldClaim);
  rename.set(updated,{uid});
  rename.set(ref,profile('mint_fox_0002'));
  await assertSucceeds(rename.commit());
  assert.equal((await getDoc(oldClaim)).exists(),false);
  assert.equal((await getDoc(updated)).data().uid,uid);
  for (let doodle = 0; doodle < 24; doodle++) {
    await assertSucceeds(setDoc(ref,{...profile('mint_fox_0002'),doodle}));
  }
  await assertSucceeds(setDoc(ref,{...profile('mint_fox_0002'),avatarPointer:ptr}));
  for (let backgroundIndex = 0; backgroundIndex < 8; backgroundIndex++) {
    await assertSucceeds(setDoc(ref,{...profile('mint_fox_0002'),backgroundIndex}));
    assert.equal((await getDoc(ref)).data().backgroundIndex,backgroundIndex);
  }
  for (const backgroundIndex of [-1,8,1.5,'3',null]) {
    await assertFails(setDoc(ref,{...profile('mint_fox_0002'),backgroundIndex}));
  }
  await assertFails(setDoc(ref,{...profile('mint_fox_0002'),backgroundIndex:3,unexpected:true}));
  await assertFails(setDoc(ref,{...profile('mint_fox_0002'),displayName:'Real name'}));
  const arbitrary = writeBatch(client);
  arbitrary.delete(updated);
  arbitrary.set(doc(client,'handles','custom_free_text'),{uid});
  arbitrary.set(ref,profile('custom_free_text'));
  await assertFails(arbitrary.commit());
  await assertSucceeds(setDoc(ref,profile('mint_fox_0002')));
  assert.equal((await getDoc(ref)).data().backgroundIndex,undefined);
  await assertFails(setDoc(ref,{...profile('mint_fox_0002'),doodle:24}));
  await assertFails(setDoc(ref,{...profile('mint_fox_0002'),avatarPointer:{...ptr,stroke:5}}));
});

test('legacy image-bearing drafts cannot publish; published icons remain readable', async () => {
  const uid='vector_contract', owner=db(uid), guest=env.unauthenticatedContext().firestore();
  const legacyDraft='designs/'+uid+'_1', legacyPublished='designs/'+uid+'_2';
  const strayIconDraft='designs/'+uid+'_3';
  const payload={png:Bytes.fromUint8Array(new Uint8Array([1,2,3]))};
  await env.withSecurityRulesDisabled(async ctx => {
    const admin=ctx.firestore();
    await setDoc(doc(admin,'config/community'),{enabled:true,writesEnabled:true,publicReadEnabled:true});
    await setDoc(doc(admin,legacyDraft),draft(uid,'1',true));
    await setDoc(doc(admin,legacyDraft,'payload','icon'),payload);
    await setDoc(doc(admin,legacyPublished),{...draft(uid,'2',true),status:'published'});
    await setDoc(doc(admin,legacyPublished,'payload','icon'),payload);
    await setDoc(doc(admin,strayIconDraft),draft(uid,'3'));
    await setDoc(doc(admin,strayIconDraft,'payload','icon'),payload);
  });
  const publish = path => updateDoc(doc(owner,path),{status:'published',updatedAt:serverTimestamp()});
  try {
    await assertFails(publish(legacyDraft));
    await assertFails(publish(strayIconDraft)); // False metadata alone does not permit publication.
    await assertFails(setDoc(doc(owner,legacyDraft,'payload','icon'),payload));
    await assertSucceeds(getDoc(doc(guest,legacyPublished,'payload','icon')));
    await assertSucceeds(updateDoc(doc(owner,legacyPublished),{status:'hidden',updatedAt:serverTimestamp()}));
    await assertFails(getDoc(doc(guest,legacyPublished,'payload','icon')));
    // Existing owner safety path remains: remove draft icon, then reclassify as vector-only.
    await assertSucceeds(deleteDoc(doc(owner,legacyDraft,'payload','icon')));
    await assertSucceeds(updateDoc(doc(owner,legacyDraft),{hasImage:false,updatedAt:serverTimestamp()}));
    await assertSucceeds(publish(legacyDraft));
  } finally {
    await env.withSecurityRulesDisabled(ctx =>
      setDoc(doc(ctx.firestore(),'config/community'),{enabled:false,writesEnabled:false,publicReadEnabled:true}));
  }
});

// The Preview app writes only generation recipes. The authenticated publication
// gateway owns reviews, metadata, and final bytes; its documents are not a client API.
test('Expert recipe queue is opt-in; trusted reviews and catalog stay server-only', async () => {
  const uid='recipe_owner', client=db(uid), other=db('recipe_other');
  const guest=env.unauthenticatedContext().firestore();
  const slot=dbRef => doc(dbRef,'expertRecipeRequests',uid,'slots','1');
  const recipe={version:2,model:1,tokenIds:[3,...Array(11).fill(0)],seed:42,format:0,motion:0,hotX:0,hotY:0};
  const pending={ownerUid:uid,createdAt:serverTimestamp(),recipe};
  const configure=async enabled => env.withSecurityRulesDisabled(async ctx => {
    const admin=ctx.firestore();
    await setDoc(doc(admin,'config/community'),{enabled:true,writesEnabled:true,publicReadEnabled:true});
    if (enabled === null) await deleteDoc(doc(admin,'config/expertRecipeQueue'));
    else await setDoc(doc(admin,'config/expertRecipeQueue'),{enabled,pilotUids:[uid]});
  });
  try {
    await configure(null);
    await assertFails(setDoc(slot(client),pending));
    await configure(false);
    await assertFails(setDoc(slot(client),pending));
    await configure(true);
    await assertFails(setDoc(slot(guest),pending));
    await assertFails(setDoc(slot(other),pending));
    const invalidRecipes = [
      {...recipe, version:1},
      {...recipe, model:2},
      {...recipe, tokenIds:[0,...Array(11).fill(0)]},
      {...recipe, tokenIds:[3,0,4,...Array(9).fill(0)]},
      {...recipe, tokenIds:[10947,...Array(11).fill(0)]},
      {...recipe, tokenIds:[3, ...Array(10).fill(0)]},
      {...recipe, tokenIds:[3.5,...Array(11).fill(0)]},
      {...recipe, seed:-1},
      {...recipe, seed:4294967296},
      {...recipe, format:1,motion:0},
      {...recipe, hotX:18},
      {...recipe, hotY:-1},
      {...recipe, prompt:'external content'},
      {...recipe, image:Bytes.fromUint8Array(new Uint8Array([1,2,3]))},
    ];
    for (const invalid of invalidRecipes) {
      await assertFails(setDoc(slot(client),{...pending,recipe:invalid}));
    }
    await assertFails(setDoc(slot(client),{...pending,ownerUid:'recipe_other'}));
    await assertFails(setDoc(slot(client),{...pending,unexpected:true}));
    await assertFails(setDoc(doc(client,'expertRecipeRequests',uid,'slots','11'),pending));
    await assertSucceeds(setDoc(slot(client),pending));
    await assertFails(updateDoc(slot(client),{recipe:{...recipe,seed:43}}));
    await assertSucceeds(getDoc(slot(client)));
    await assertFails(getDoc(slot(other)));
    await assertFails(getDoc(slot(guest)));
    await assertFails(deleteDoc(slot(client)));

    // A valid animated recipe is permitted; the uploaded file itself never is.
    const gifSlot = doc(client,'expertRecipeRequests',uid,'slots','2');
    const gifRecipe = {...recipe,format:1,motion:1};
    const gifBytes = Bytes.fromUint8Array(new Uint8Array([71,73,70,56,57,97]));
    await assertFails(setDoc(gifSlot,{...pending,recipe:gifRecipe,payload:gifBytes}));
    await assertFails(setDoc(gifSlot,{...pending,recipe:{...gifRecipe,payloadBase64:'R0lGODlh'}}));
    await assertSucceeds(setDoc(gifSlot,{...pending,recipe:gifRecipe}));

    // Actual V2 gateway storage paths are not client endpoints, including
    // a verified admitted owner and an otherwise open public catalog.
    const receipt='a'.repeat(64);
    const paths=[
      ['expertV2TrustedJobs',receipt],
      ['expertV2PrivateReviews',receipt],
      ['expertV2PublicMedia',receipt],
      ['expertV2PublicationCounts',receipt],
      ['expertV2PublicFeed','recent'],
    ];
    const attempted={ownerUid:uid,mime:'image/gif',payload:gifBytes,status:'published'};
    for (const [collection,id] of paths) {
      await assertFails(setDoc(doc(client,collection,id),attempted));
      await assertFails(setDoc(doc(other,collection,id),attempted));
      if (collection !== 'expertV2PublicFeed') {
        await env.withSecurityRulesDisabled(ctx => setDoc(doc(ctx.firestore(),collection,id),attempted));
        try {
          await assertFails(getDoc(doc(client,collection,id)));
          await assertFails(getDoc(doc(guest,collection,id)));
          await assertFails(updateDoc(doc(client,collection,id),{status:'hidden'}));
          await assertFails(deleteDoc(doc(client,collection,id)));
        } finally {
          await env.withSecurityRulesDisabled(ctx => deleteDoc(doc(ctx.firestore(),collection,id)));
        }
      }
    }

    const feed = clientDb => doc(clientDb,'expertV2PublicFeed','recent');
    await env.withSecurityRulesDisabled(ctx => setDoc(feed(ctx.firestore()),{items:[]}));
    await assertFails(getDoc(feed(guest))); // Catalog reads use the gateway, not Firestore.
    await assertFails(getDoc(feed(client)));
    await assertFails(updateDoc(feed(client),{items:[]}));
  } finally {
    await env.withSecurityRulesDisabled(async ctx => {
      const admin=ctx.firestore();
      await deleteDoc(slot(admin));
      await deleteDoc(doc(admin,'expertRecipeRequests',uid,'slots','2'));
      await deleteDoc(doc(admin,'expertV2PublicFeed','recent'));
      await deleteDoc(doc(admin,'config/expertRecipeQueue'));
      await setDoc(doc(admin,'config/community'),{enabled:false,writesEnabled:false,publicReadEnabled:true});
    });
  }
});
