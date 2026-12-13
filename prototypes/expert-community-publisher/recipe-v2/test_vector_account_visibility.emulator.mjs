import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { initializeTestEnvironment, assertSucceeds, assertFails } from '@firebase/rules-unit-testing';
import {
  collection, doc, getDoc, getDocs, limit, query, serverTimestamp, setDoc, updateDoc, where
} from 'firebase/firestore';

const projectId = 'demo-pointify-vector';
if (!/^127\.0\.0\.1:[1-9]\d{1,4}$/.test(process.env.FIRESTORE_EMULATOR_HOST ?? '')) {
  throw new Error('This integration test requires a demo loopback Firestore emulator');
}
const env = await initializeTestEnvironment({
  projectId,
  firestore: { rules: readFileSync('candidate.rules', 'utf8') }
});

const a = 'fake_owner_one';
const b = 'fake_owner_two';
const design = (uid, slot, status) => ({
  ownerUid: uid, slot: String(slot), status, title: 'Pointer ' + slot, description: '',
  category: 'classic', version: 1, pointer: {
    shape: 'Arrow', fill: -1, outline: -16777216, size: 32,
    stroke: 1, opacity: 1, x: 0.25, y: 0.25
  }, hasImage: false, rating: 0, createdAt: serverTimestamp(), updatedAt: serverTimestamp()
});
const flip = (hidden, revision) => JSON.parse(execFileSync('python3',
  ['vector_visibility_demo.py', String(hidden), String(revision)], { encoding: 'utf8' }));
const feed = async db => (await getDocs(query(collection(db, 'designs'),
  where('status', '==', 'published'), limit(20)))).docs.map(d => d.id).sort();

try {
  await env.withSecurityRulesDisabled(async context => {
    const db = context.firestore();
    await setDoc(doc(db, 'config/community'), { enabled: true, publicReadEnabled: true, writesEnabled: true });
    await setDoc(doc(db, 'profiles', a), { handle: 'lunar_fox_1234', displayName: 'lunar_fox_1234' });
    await setDoc(doc(db, 'profiles', b), { handle: 'mint_otter_1234', displayName: 'mint_otter_1234' });
    await setDoc(doc(db, 'handles', 'lunar_fox_1234'), { uid: a });
    await setDoc(doc(db, 'designs', a + '_1'), design(a, 1, 'published'));
    await setDoc(doc(db, 'designs', a + '_2'), design(a, 2, 'draft'));
    await setDoc(doc(db, 'designs', a + '_3'), design(a, 3, 'hidden'));
    await setDoc(doc(db, 'designs', b + '_1'), design(b, 1, 'published'));
  });
  const owner = env.authenticatedContext(a, { email_verified: true }).firestore();
  const other = env.authenticatedContext(b, { email_verified: true }).firestore();
  const guest = env.unauthenticatedContext().firestore();
  const first = a + '_1', second = a + '_2', otherId = b + '_1';
  assert.deepEqual(await feed(guest), [first, otherId].sort());
  await assertSucceeds(getDoc(doc(other, 'profiles', a)));
  assert.deepEqual(flip(true, 0), { state: 'hidden', revision: 1 });
  assert.deepEqual(await feed(guest), [otherId]);
  await assertFails(getDoc(doc(guest, 'designs', first)));
  await assertFails(getDoc(doc(other, 'designs', first)));
  await assertFails(getDoc(doc(other, 'profiles', a)));
  await assertFails(getDoc(doc(other, 'handles', 'lunar_fox_1234')));
  await assertFails(getDoc(doc(owner, 'communityVectorAccountVisibility', a)));
  await assertFails(setDoc(doc(owner, 'communityVectorAccountVisibility', a), { state: 'visible' }));
  assert.equal((await assertSucceeds(getDoc(doc(owner, 'designs', first)))).data().status, 'hidden');
  await assertSucceeds(getDoc(doc(owner, 'profiles', a)));
  await assertFails(updateDoc(doc(owner, 'designs', second), { status: 'published', updatedAt: serverTimestamp() }));
  assert.deepEqual(flip(false, 1), { state: 'visible', revision: 2 });
  assert.deepEqual(await feed(guest), [first, otherId].sort());
  await assertSucceeds(getDoc(doc(guest, 'designs', first)));
  await assertSucceeds(getDoc(doc(other, 'profiles', a)));
  assert.equal((await getDoc(doc(owner, 'designs', a + '_3'))).data().status, 'hidden');
  // Identical input is permitted after restoring, so prior failure is attributable to the fence.
  await assertSucceeds(updateDoc(doc(owner, 'designs', second), { status: 'published', updatedAt: serverTimestamp() }));
  console.log('Vector privacy: real Firestore transaction, guest feed, owner-only retained visibility and write fence verified');
} finally {
  await env.cleanup();
}
