import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
import { initializeTestEnvironment, assertSucceeds, assertFails } from '@firebase/rules-unit-testing';
import {
  Bytes, deleteDoc, doc, getDoc, runTransaction, serverTimestamp, setDoc, writeBatch
} from 'firebase/firestore';

const host = process.env.FIRESTORE_EMULATOR_HOST ?? '';
if (!/^127\.0\.0\.1:[1-9]\d{1,4}$/.test(host)) throw new Error('demo Firestore loopback required');
const base = readFileSync('vector-demo-base.rules', 'utf8').trimEnd();
const append = ['backup-writer-fence.rules.inc', 'backup-writer-fence.demo.rules.inc']
  .map(name => readFileSync(name, 'utf8').trimEnd().split('\n').map(line => '    ' + line).join('\n')).join('\n');
const end = '\n  }\n}';
assert(base.endsWith(end), 'expected one terminal Rules scope');
const env = await initializeTestEnvironment({
  projectId: 'demo-pointify-erasure',
  firestore: { rules: base.slice(0, -end.length) + '\n' + append + end }
});
const A = 'fake_fence_owner', B = 'fake_fence_neighbour', C = 'fake_fence_empty';
const owned = (db, uid) => doc(db, 'pointifyPrivateBackups', uid, 'snapshots', 'current');
const gate = (db, uid) => doc(db, 'communityVectorAccountVisibility', uid);
const wire = (revision, sentinel = 'synthetic backup fixture') => ({
  schema: 1, revision, payload: Bytes.fromUint8Array(new TextEncoder().encode(sentinel)),
  updatedAt: serverTimestamp()
});
const verified = uid => env.authenticatedContext(uid, { email_verified: true }).firestore();
const startRealFence = uid => promisify(execFile)('python3', ['backup_fence_demo.py', uid], { timeout: 20000 });

try {
  const a = verified(A), b = verified(B), c = verified(C);
  const unverified = env.authenticatedContext(A, { email_verified: false }).firestore();
  const guest = env.unauthenticatedContext().firestore();
  await env.withSecurityRulesDisabled(context =>
    setDoc(doc(context.firestore(), 'config', 'privateBackup'), { enabled: true }));
  await assertFails(getDoc(owned(guest, A)));
  await assertFails(getDoc(owned(unverified, A)));
  await assertFails(setDoc(owned(unverified, A), wire(1)));
  await assertSucceeds(setDoc(owned(a, A), wire(1)));
  assert.equal((await assertSucceeds(getDoc(owned(a, A)))).data().revision, 1);
  await assertFails(getDoc(owned(b, A)));
  await assertFails(setDoc(owned(b, A), wire(2)));
  await assertFails(deleteDoc(owned(b, A)));
  await assertSucceeds(deleteDoc(owned(a, A)));
  await assertSucceeds(setDoc(owned(a, A), wire(1)));

  // Reversible Community hiding must not affect a private backup.
  await env.withSecurityRulesDisabled(context => setDoc(gate(context.firestore(), A), { state: 'hidden' }));
  // #159 expects both markers to agree in normal operation; fixture sets both.
  const {createHash} = await import('node:crypto');
  const hash = createHash('sha256').update(A).digest('hex');
  await env.withSecurityRulesDisabled(context =>
    setDoc(doc(context.firestore(), 'communityAccountVisibility', hash), { state: 'hidden' }));
  await assertSucceeds(setDoc(owned(a, A), wire(2)));
  await assertSucceeds(setDoc(owned(b, B), wire(1)));

  // An old client may already have read the current backup before erasure.
  // Hold its callback until the real #159 transaction commits the two fences.
  let notifyRead, release;
  const readStarted = new Promise(ok => { notifyRead = ok; });
  const allowCommit = new Promise(ok => { release = ok; });
  const alreadyOpen = assertFails(runTransaction(a, async tx => {
    const before = await tx.get(owned(a, A));
    assert.equal(before.data().revision, 2);
    notifyRead();
    await allowCommit;
    tx.set(owned(a, A), wire(3, 'stale client save'));
  }, { maxAttempts: 1 }));
  try {
    await Promise.race([readStarted, alreadyOpen.then(() => { throw new Error('client did not read'); })]);
    await startRealFence(A);
  } finally {
    release();
  }
  await alreadyOpen;
  assert.equal((await assertSucceeds(getDoc(owned(a, A)))).data().revision, 2);
  await assertFails(setDoc(owned(a, A), wire(3)));
  await assertFails(deleteDoc(owned(a, A)));
  await assertFails(getDoc(gate(a, A)));
  await assertFails(deleteDoc(gate(a, A)));
  const combined = writeBatch(a);
  combined.set(gate(a, A), { state: 'visible' });
  combined.set(owned(a, A), wire(3));
  await assertFails(combined.commit());
  assert.equal((await getDoc(owned(a, A))).data().revision, 2);

  await startRealFence(C);
  await assertFails(setDoc(owned(c, C), wire(1)));
  await assertSucceeds(setDoc(owned(b, B), wire(2)));
  assert.equal((await getDoc(owned(b, B))).data().revision, 2);
  await env.withSecurityRulesDisabled(context => setDoc(gate(context.firestore(), B), { invalid: 1 }));
  await assertFails(setDoc(owned(b, B), wire(3)));
  // Admin SDK deliberately bypasses Security Rules: this must be addressed
  // by trusted writer fencing before enabling the backup cleanup worker.
  await env.withSecurityRulesDisabled(context => setDoc(owned(context.firestore(), A), wire(3)));
  assert.equal((await getDoc(owned(a, A))).data().revision, 3);
  console.log('Demo: check 3 writes, stale transaction in-flight fence, neighbor, malformed state, and confirmed Admin bypass passed');
} finally {
  await env.cleanup();
}
