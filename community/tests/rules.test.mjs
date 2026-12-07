import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { initializeTestEnvironment, assertSucceeds, assertFails } from '@firebase/rules-unit-testing';
import { doc, setDoc, updateDoc, getDoc, getDocs, collection, query, where, limit, serverTimestamp, Bytes, deleteDoc, writeBatch, increment, orderBy } from 'firebase/firestore';

let env;
const db = uid => env.authenticatedContext(uid).firestore();
const ptr = {shape:'Arrow',fill:-1,outline:-16777216,size:28,stroke:1.5,opacity:1,x:.16,y:.12};
const draft = (uid,slot='1',hasImage=false) => ({ownerUid:uid,slot,title:'Pointer',description:'',category:'classic',version:1,pointer:ptr,hasImage,status:'draft',rating:0,createdAt:serverTimestamp(),updatedAt:serverTimestamp()});
before(async () => {
  env = await initializeTestEnvironment({projectId:'demo-pointify-community',firestore:{rules:readFileSync('firestore.rules','utf8')}});
  await env.clearFirestore();
  await env.withSecurityRulesDisabled(async ctx => {
    const admin=ctx.firestore();
    await setDoc(doc(admin,'config/community'),{enabled:true});
    for (const uid of ['alice','bob']) await setDoc(doc(admin,'members',uid),{active:true});
  });
});
after(async () => { await env?.cleanup(); });

test('closed pilot, ownership, bounded schema, publication and interactions', async () => {
  const a=db('alice'), b=db('bob'), stranger=db('mallory');
  const path='designs/alice_1';
  await assertFails(setDoc(doc(stranger,'members/mallory'),{active:true}));
  await assertFails(setDoc(doc(stranger,'designs/mallory_1'),draft('mallory')));
  await assertFails(setDoc(doc(a,'config/community'),{enabled:false}));
  await assertFails(setDoc(doc(b,path),draft('alice')));
  await assertFails(setDoc(doc(a,'designs/alice_11'),draft('alice','11')));
  await assertFails(setDoc(doc(a,path),{...draft('alice'),stars:99999}));
  await assertFails(setDoc(doc(a,path),{...draft('alice'),rating:1}));
  await assertFails(setDoc(doc(a,path),{...draft('alice'),pointer:{...ptr,size:'28'}}));
  await assertFails(setDoc(doc(a,path),{...draft('alice'),pointer:{...ptr,fill:0}}));
  await assertFails(setDoc(doc(a,path),{...draft('alice'),pointer:{...ptr,shape:'hidden'}}));
  await assertSucceeds(setDoc(doc(a,path),draft('alice','1',true)));
  await assertFails(getDoc(doc(b,path)));
  await assertFails(updateDoc(doc(a,path),{status:'published',updatedAt:serverTimestamp()}));
  const image=doc(a,path,'payload','icon');
  await assertFails(setDoc(image,{png:Bytes.fromUint8Array(new Uint8Array(51201))}));
  // Rules enforce byte bounds only; decoder validation is a separate client gate.
  await assertSucceeds(setDoc(image,{png:Bytes.fromUint8Array(new Uint8Array([1,2,3]))}));
  await assertFails(getDoc(doc(b,path,'payload','icon')));
  await assertSucceeds(updateDoc(doc(a,path),{hasImage:false,updatedAt:serverTimestamp()}));
  await assertFails(updateDoc(doc(a,path),{status:'published',updatedAt:serverTimestamp()}));
  await assertSucceeds(updateDoc(doc(a,path),{hasImage:true,updatedAt:serverTimestamp()}));
  // Publishing and changing/removing the icon in one atomic batch must fail.
  const removeDuringPublish=writeBatch(a);
  removeDuringPublish.update(doc(a,path),{status:'published',updatedAt:serverTimestamp()});
  removeDuringPublish.delete(image);
  await assertFails(removeDuringPublish.commit());
  const replaceDuringPublish=writeBatch(a);
  replaceDuringPublish.update(doc(a,path),{status:'published',updatedAt:serverTimestamp()});
  replaceDuringPublish.set(image,{png:Bytes.fromUint8Array(new Uint8Array([9]))});
  await assertFails(replaceDuringPublish.commit());
  await assertSucceeds(updateDoc(doc(a,path),{status:'published',updatedAt:serverTimestamp()}));
  await assertSucceeds(getDoc(doc(b,path)));
  await assertSucceeds(getDoc(doc(b,path,'payload','icon')));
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
  await assertFails(vote(a,'alice',1));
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
  await assertSucceeds(setDoc(doc(b,path,'comments','bob'),{text:'Nice',updatedAt:serverTimestamp()}));
  await assertFails(setDoc(doc(b,path,'comments','bob'),{text:'x'.repeat(501),updatedAt:serverTimestamp()}));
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

test('admission revocation, anonymous access and bounded gallery queries', async () => {
  const a=db('alice'), b=db('bob');
  const anonymous=env.unauthenticatedContext().firestore();
  await env.withSecurityRulesDisabled(async ctx => {
    const admin=ctx.firestore();
    await setDoc(doc(admin,'config/community'),{enabled:true});
    await setDoc(doc(admin,'members/bob'),{active:true});
  });
  const path='designs/alice_2';
  await assertSucceeds(setDoc(doc(a,path),draft('alice','2')));
  await assertSucceeds(updateDoc(doc(a,path),{status:'published',updatedAt:serverTimestamp()}));
  await assertFails(getDoc(doc(anonymous,path)));
  await assertFails(getDocs(query(collection(anonymous,'designs'),where('status','==','published'),limit(20))));
  await assertFails(getDocs(query(collection(b,'designs'),where('status','==','published'),limit(21))));
  await assertSucceeds(getDocs(query(collection(b,'designs'),where('status','==','published'),limit(20))));
  await assertFails(setDoc(doc(b,'profiles/alice'),{displayName:'Impersonation',bio:'',updatedAt:serverTimestamp()}));
  await assertSucceeds(setDoc(doc(b,'profiles/bob'),{displayName:'Bob',bio:'',updatedAt:serverTimestamp()}));
  await assertFails(setDoc(doc(b,'profiles/bob'),{displayName:'Bob',bio:'',email:'private@example.invalid',updatedAt:serverTimestamp()}));
  await assertSucceeds(getDoc(doc(a,'profiles/bob')));
  await assertFails(getDocs(collection(a,'profiles')));
  await env.withSecurityRulesDisabled(ctx => updateDoc(doc(ctx.firestore(),'members/bob'),{active:false}));
  await assertFails(getDoc(doc(b,path)));
  await assertFails(setDoc(doc(b,'profiles/bob'),{displayName:'Bob',bio:'changed',updatedAt:serverTimestamp()}));
  // Revocation does not deny the member's explicit right to remove their own profile.
  await assertSucceeds(deleteDoc(doc(b,'profiles/bob')));
  await assertFails(getDoc(doc(anonymous,'profiles/alice')));
});
