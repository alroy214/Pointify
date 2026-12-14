import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { initializeTestEnvironment, assertFails, assertSucceeds } from '@firebase/rules-unit-testing';
import { arrayRemove, doc, getDocFromServer, setDoc, writeBatch, Timestamp } from 'firebase/firestore';

if (!/^127\.0\.0\.1:[1-9]\d{1,4}$/.test(process.env.FIRESTORE_EMULATOR_HOST ?? ''))
  throw new Error('loopback emulator required');
const rules = `rules_version = '2';
service cloud.firestore { match /databases/{database}/documents {
  function freshErasureAuth() {
    return request.auth != null && request.auth.token.email_verified == true
      && request.auth.token.auth_time is int
      && timestamp.value(request.auth.token.auth_time * 1000) <= request.time
      && timestamp.value(request.auth.token.auth_time * 1000) >= request.time - duration.value(5, 'm');
  }
  function ownsExactExpertErasure(id, media) {
    let proof = get(/databases/$(database)/documents/accountErasureVerifiedExpertOwnership/$(id)).data;
    return freshErasureAuth() && id.matches('^[a-f0-9]{64}$')
      && proof.ownerUid == request.auth.uid && proof.publicationId == id && proof.schema == 1
      && proof.mediaSha256 == media.sha256 && media.status == 'published'
      && (!('ownerKey' in media) || media.ownerKey == proof.ownerKey);
  }
  function exactFeedErase() {
    let before = resource.data.ids;
    let after = request.resource.data.ids;
    let removed = before.removeAll(after);
    let id = removed[0];
    let mediaPath = /databases/$(database)/documents/expertV2PublicMedia/$(id);
    return before is list && after is list && before.size() <= 20 && removed.size() == 1
      && id is string && before.size() == after.size()+1 && after == before.removeAll([id])
      && request.resource.data.diff(resource.data).affectedKeys().hasOnly(['ids'])
      && ownsExactExpertErasure(id, get(mediaPath).data) && !existsAfter(mediaPath);
  }
  match /accountErasureVerifiedExpertOwnership/{id} { allow read, write: if false; }
  match /expertV2PublicMedia/{id} {
    allow delete: if ownsExactExpertErasure(id, resource.data)
      && !(id in getAfter(/databases/$(database)/documents/expertV2PublicFeed/recent).data.ids);
  }
  match /expertV2PublicFeed/recent { allow update: if exactFeedErase(); }
  ${readFileSync(new URL('./firebase-spark-owner-manifest.rules.inc', import.meta.url), 'utf-8')}
} }`;
const env = await initializeTestEnvironment({ projectId: 'demo-pointify-spark-expert-erasure', firestore: { rules } });
const uid = 'fixture_owner', peer = 'fixture_peer';
const a = 'a'.repeat(64), b = 'b'.repeat(64), c = 'c'.repeat(64), m = 'd'.repeat(64);
const t = Math.floor(Date.now() / 1e3);
const auth = (sub, auth_time, email_verified=true) =>
  env.authenticatedContext(sub, {auth_time, email_verified}).firestore();
const fresh = auth(uid, t-1), stale = auth(uid, t-600), other = auth(peer, t-1);
const media = (db, id) => doc(db, 'expertV2PublicMedia', id);
const feed = db => doc(db, 'expertV2PublicFeed', 'recent');
const header = db => doc(db, 'accountErasureExpertManifests', uid);
const page = (db,id=m) => doc(header(db), 'pages', id+'_000');
const fields = { schema: 1, manifestId: m, expiresAt: Timestamp.fromMillis(Date.now()+600000) };
const gone = (db, id, listed, value=arrayRemove(id)) => {
  const batch = writeBatch(db);
  if (listed) batch.update(feed(db), { ids:value });
  batch.delete(media(db,id));
  return batch.commit();
};
try {
  await env.withSecurityRulesDisabled(async context => {
    const db = context.firestore();
    await setDoc(header(db), {...fields, pageCount:1});
    await setDoc(page(db), {...fields, publications: []});
    await setDoc(page(db,a), {...fields, manifestId:a, publications: []});
    await setDoc(feed(db), {ids:[b,a], preserve:true});
    for (const [id, who] of [[a,uid],[b,peer],[c,uid]]) {
      await setDoc(media(db,id), {status:'published', sha256:id});
      await setDoc(doc(db,'accountErasureVerifiedExpertOwnership',id),
        {schema:1, ownerUid:who, publicationId:id, mediaSha256:id, ownerKey:'fixture'});
    }
  });
  await assertSucceeds(getDocFromServer(header(fresh)));
  await assertSucceeds(getDocFromServer(page(fresh)));
  await assertFails(getDocFromServer(page(fresh,a)));
  await assertFails(getDocFromServer(header(other)));
  await assertFails(getDocFromServer(header(stale)));
  await assertFails(getDocFromServer(header(auth(uid,t-1,false))));
  await assertFails(getDocFromServer(header(env.unauthenticatedContext().firestore())));
  await assertFails(setDoc(header(fresh), {...fields, manifestId:a}));
  await assertFails(getDocFromServer(feed(fresh)));
  await assertFails(getDocFromServer(media(fresh,a)));
  await assertFails(gone(fresh,b,true));
  await assertFails(gone(stale,a,true));
  await assertFails(gone(fresh,a,false)); // Stale membership cannot leave a dangling link.
  await assertFails(gone(fresh,a,true,arrayRemove(a,b))); // Cannot remove a peer's entry.
  await assertFails(gone(fresh,c,true)); // An unnecessary feed transform is denied.
  await assertSucceeds(gone(fresh,a,true));
  await assertSucceeds(gone(fresh,c,false));
  await env.withSecurityRulesDisabled(async context => {
    const db = context.firestore();
    assert.deepEqual((await getDocFromServer(feed(db))).data(), {ids:[b], preserve:true});
    assert.equal((await getDocFromServer(media(db,b))).exists(), true);
    assert.equal((await getDocFromServer(media(db,a))).exists(), false);
    assert.equal((await getDocFromServer(media(db,c))).exists(), false);
  });
} finally {
  await env.cleanup();
}
