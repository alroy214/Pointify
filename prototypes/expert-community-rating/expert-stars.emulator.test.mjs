import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { after, before, test } from 'node:test';
import { assertFails, assertSucceeds, initializeTestEnvironment } from '@firebase/rules-unit-testing';
import { deleteDoc, doc, getDocFromServer, runTransaction, serverTimestamp, setDoc, writeBatch } from 'firebase/firestore';

const projectId = 'demo-pointify-expert-stars';
const baselineHash = 'b02ba5ca8b4019d967a9604ae7d654e46f2ac331a93fe19605324f38981cea5e';
const hash = (text) => createHash('sha256').update(text).digest('hex');
const actor = 'synthetic-voter';
const peer = 'synthetic-peer';
const owner = 'synthetic-author';
const trusted = 'a'.repeat(64);
const older = 'b'.repeat(64);
const unbound = 'c'.repeat(64);
const missing = 'd'.repeat(64);
const late = 'e'.repeat(64);
const digest = hash('synthetic-image-fingerprint');
let env;

const db = (uid, emailVerified = true) => env.authenticatedContext(uid, {
  email_verified: emailVerified,
  firebase: { sign_in_provider: 'password' },
}).firestore();

const ratingPath = (id) => 'expertV2Ratings/' + id;
const votePath = (id, uid) => ratingPath(id) + '/stars/' + uid;
const target = (id) => 'expertV2PublicMedia/' + id;
const erasure = (uid) => 'communityAccountErasureOperations/' + hash('pointify-preview-erasure:' + uid);
const marker = 'communityAccountVisibility/' + hash(owner);
const proof = (id) => 'accountErasureVerifiedExpertOwnership/' + id;
const meta = { status: 'published', mime: 'image/png', sha256: digest };

function seeded(path, data) {
  return env.withSecurityRulesDisabled((ctx) => setDoc(doc(ctx.firestore(), path), data));
}

async function choose(viewer, uid, id, selected, mediaSha256 = digest) {
  return runTransaction(viewer, async (tx) => {
    const countRef = doc(viewer, ratingPath(id));
    const voteRef = doc(viewer, votePath(id, uid));
    const count = (await tx.get(countRef)).data()?.rating ?? 0;
    const hadVote = (await tx.get(voteRef)).exists();
    if (hadVote === selected) return count;
    const rating = count + (selected ? 1 : -1);
    tx.set(countRef, { rating, mediaSha256 });
    if (selected) tx.set(voteRef, { actorUid: uid, createdAt: serverTimestamp(), mediaSha256 });
    else tx.delete(voteRef);
    return rating;
  });
}

before(async () => {
  assert.match(process.env.FIRESTORE_EMULATOR_HOST ?? '', /^(127\.0\.0\.1|localhost):[0-9]{2,5}$/);
  const baseline = readFileSync(process.env.POINTIFY_EXPERT_STAR_BASELINE);
  assert.equal(hash(baseline), baselineHash);
  const fragment = readFileSync(new URL('./firestore.fragment.rules', import.meta.url), 'utf8');
  const text = baseline.toString('utf8');
  const ending = /\n[ \t]*}\s*\n[ \t]*}\s*$/;
  assert.match(text, ending);
  const rules = text.replace(ending, () => '\n' + fragment + '\n  }\n}\n');
  env = await initializeTestEnvironment({ projectId, firestore: { rules } });
  await env.clearFirestore();
  await seeded('config/community', { enabled: true, publicReadEnabled: true, writesEnabled: true });
  await seeded('config/expertRecipeQueue', { enabled: true });
  await seeded('config/nativeAccountDeletion', {
    schema: 1, ownerIndexVersion: 1, writerFenceVersion: 1, publicReaderVersion: 1,
  });
  for (const uid of [actor, peer, owner]) {
    await seeded('members/' + uid, { accountDeletionHold: false });
  }
  await seeded(target(trusted), { ...meta, ownerKey: hash(owner) });
  await seeded(target(late), { ...meta, ownerKey: hash(owner) });
  await seeded(target(older), meta);
  await seeded(target(unbound), meta);
  await seeded(proof(older), { schema: 1, publicationId: older, mediaSha256: digest, ownerUid: owner });
  await seeded(proof(unbound), { schema: 1, publicationId: unbound, mediaSha256: hash('different-source'), ownerUid: owner });
});
after(() => env?.cleanup());

test('ordinary and independently attributed legacy images enforce exact one-vote and public truth', async () => {
  const vd = db(actor);
  const pd = db(peer);
  assert.equal(await assertSucceeds(choose(vd, actor, trusted, true)), 1);
  assert.equal(await assertSucceeds(choose(vd, actor, trusted, true)), 1);
  assert.equal(await assertSucceeds(choose(pd, peer, trusted, true)), 2);
  assert.equal(await assertSucceeds(choose(vd, actor, trusted, false)), 1);
  await assertFails(setDoc(doc(pd, ratingPath(trusted)), { rating: 20, mediaSha256: digest }));
  await assertFails(deleteDoc(doc(vd, votePath(trusted, peer))));
  await assertFails(choose(vd, actor, missing, true));
  await assertFails(choose(vd, actor, unbound, true));
  await assertFails(choose(vd, actor, older, true, hash('wrong-revision')));
  assert.equal(await assertSucceeds(choose(vd, actor, older, true)), 1);

  await seeded(marker, { state: 'hidden', revision: 1 });
  await assertFails(getDocFromServer(doc(vd, ratingPath(trusted))));
  await assertFails(choose(pd, peer, older, true));
  await seeded(marker, { state: 'visible', revision: 2 });
  assert.equal((await assertSucceeds(getDocFromServer(doc(vd, ratingPath(trusted))))).data().rating, 1);
  await seeded(target(trusted), { status: 'withdrawn', ownerKey: hash(owner) });
  await assertFails(getDocFromServer(doc(vd, ratingPath(trusted))));
  await assertFails(choose(pd, peer, trusted, false));
  const guest = env.unauthenticatedContext().firestore();
  await assertFails(getDocFromServer(doc(guest, ratingPath(older))));
});

test('preparing actor can remove only its own vote; hidden target and late new vote remain fenced', async () => {
  const vd = db(actor);
  const pd = db(peer);
  assert.equal(await assertSucceeds(choose(pd, peer, older, true)), 2);
  const deletionDb = db(actor, false);
  const prematureCleanup = writeBatch(deletionDb);
  prematureCleanup.set(doc(deletionDb, ratingPath(older)), { rating: 1, mediaSha256: digest });
  prematureCleanup.delete(doc(deletionDb, votePath(older, actor)));
  await assertFails(prematureCleanup.commit());
  await seeded(erasure(actor), {
    schema: 1, uid: actor, createdAtMs: 1,
    clientReceipt: hash('synthetic-receipt'), state: 'preparing', requestedAt: serverTimestamp(),
  });
  await seeded(marker, { state: 'hidden', revision: 3 });
  const fake = writeBatch(vd);
  fake.set(doc(vd, ratingPath(older)), { rating: 3, mediaSha256: digest });
  fake.set(doc(vd, votePath(older, actor)), { actorUid: actor, createdAt: serverTimestamp(), mediaSha256: digest });
  await assertFails(fake.commit());
  const peerVote = writeBatch(vd);
  peerVote.set(doc(vd, ratingPath(older)), { rating: 1, mediaSha256: digest });
  peerVote.delete(doc(vd, votePath(older, peer)));
  await assertFails(peerVote.commit());
  await assertFails(deleteDoc(doc(vd, votePath(older, actor))));
  const cleanup = writeBatch(deletionDb);
  cleanup.set(doc(deletionDb, ratingPath(older)), { rating: 1, mediaSha256: digest });
  cleanup.delete(doc(deletionDb, votePath(older, actor)));
  await assertSucceeds(cleanup.commit());
  await seeded(marker, { state: 'visible', revision: 4 });
  assert.equal((await assertSucceeds(getDocFromServer(doc(pd, ratingPath(older))))).data().rating, 1);
  const lateWrite = writeBatch(vd);
  lateWrite.set(doc(vd, ratingPath(late)), { rating: 1, mediaSha256: digest });
  lateWrite.set(doc(vd, votePath(late, actor)), { actorUid: actor, createdAt: serverTimestamp(), mediaSha256: digest });
  await assertFails(lateWrite.commit());
});
