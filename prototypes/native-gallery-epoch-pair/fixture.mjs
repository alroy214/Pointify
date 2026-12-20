import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { readFile } from "node:fs/promises";
import { assertFails, assertSucceeds, initializeTestEnvironment } from "@firebase/rules-unit-testing";
import { deleteField, doc, getDoc, increment, serverTimestamp, setDoc, updateDoc, writeBatch } from "firebase/firestore";

const projectId = "demo-pointify-native-epoch";
assert.match(process.env.FIRESTORE_EMULATOR_HOST ?? "", /^127\.0\.0\.1:([1-9][0-9]{1,4})$/);
assert.equal(process.env.GCLOUD_PROJECT, projectId);
const rules = await readFile(new URL("./fixture.rules", import.meta.url), "utf8");
const env = await initializeTestEnvironment({ projectId, firestore: { rules } });
const uid = "synthetic_owner";
const id = uid + "_1";
const epochPath = "publicCursorLibraryControl/nativeEpoch";
const epoch = "a".repeat(64);
const owner = env.authenticatedContext(uid, { email_verified: true }).firestore();
const neighbor = env.authenticatedContext("synthetic_neighbor", { email_verified: true }).firestore();
const guest = env.unauthenticatedContext().firestore();
const freshNow = Math.floor(Date.now() / 1000) - 30;
const erasedOwner = env.authenticatedContext(uid, { email_verified: false, auth_time: freshNow }).firestore();
const staleOwner = env.authenticatedContext(uid, { email_verified: false, auth_time: freshNow - 600 }).firestore();
const sha = (value) => createHash("sha256").update(value).digest("hex");
const vectorOwner = "communityVectorOwnerVisibility/" + uid;
const vectorErasure = "communityVectorAccountVisibility/" + uid;
const expertOwner = "communityAccountVisibility/" + sha(uid);
const eraseOperation = "communityAccountErasureOperations/" + sha("pointify-preview-erasure:" + uid);
const receipt = "c".repeat(64);
const eraseReceipt = "communityAccountErasureClientReceipts/" + receipt;
const incarnation = new Date("2026-12-01T00:00:00Z");

async function seed({ initial = true, state = "draft", count = 0, blocked = false, attributed = true } = {}) {
  await env.clearFirestore();
  await env.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await setDoc(doc(db, "fixtureConfig/community"), { writesEnabled: !blocked });
    await setDoc(doc(db, "fixtureConfig/expert"), { requireAttributedPublicMedia: attributed });
    await setDoc(doc(db, "designs", id), {
      ownerUid: uid, slot: "1", status: state, version: 1, hasImage: false, createdAt: incarnation,
    });
    if (initial) await setDoc(doc(db, epochPath), { schema: 1, epoch, revision: count });
  });
}

function pair(db, action, { withDesign = true, marker = {}, canonical = {} } = {}) {
  const batch = writeBatch(db);
  const time = serverTimestamp();
  const update = {
    publish: { status: "published", updatedAt: time },
    hide: { status: "hidden", updatedAt: time, ownerManualHide: {
      prior: "published", incarnation, generationMs: null, hiddenAt: time,
    } },
    restore: { status: "published", updatedAt: time, ownerManualHide: deleteField() },
  }[action];
  if (withDesign) batch.update(doc(db, "designs", id), { ...update, ...canonical });
  batch.update(doc(db, epochPath), { revision: increment(1), design: id, action, updatedAt: time, ...marker });
  return batch.commit();
}

function accountPair(db, hidden, { vector = true, expert = true, slot = true, action } = {}) {
  const batch = writeBatch(db);
  const updatedAt = serverTimestamp();
  const state = hidden ? "hidden" : "visible";
  if (vector) batch.set(doc(db, vectorOwner), { state, updatedAt });
  if (expert) batch.set(doc(db, expertOwner), { state, updatedAt, source: "firebase-owner-visibility" });
  if (slot) batch.update(doc(db, "designs", id), { status: hidden ? "account_hidden" : "published", updatedAt });
  batch.update(doc(db, epochPath), { revision: increment(1), design: "account",
    action: action ?? (hidden ? "account-hide" : "account-restore"), updatedAt });
  return batch.commit();
}

function erasurePair(db, { omit, receiptState = "in_process", targetOwner = uid } = {}) {
  const batch = writeBatch(db);
  const requestedAt = serverTimestamp();
  const erasing = { state: "erasing", revision: 0 };
  const records = {
    [vectorErasure]: erasing, [expertOwner]: erasing,
    [eraseOperation]: { schema: 1, uid: targetOwner, state: "preparing", createdAtMs: 1000,
      clientReceipt: receipt, requestedAt },
    [eraseReceipt]: { state: receiptState },
  };
  for (const [path, fields] of Object.entries(records)) {
    if (path !== omit) batch.set(doc(db, path), fields);
  }
  batch.update(doc(db, epochPath), { revision: increment(1), design: "account", action: "erase",
    updatedAt: requestedAt });
  return batch.commit();
}

async function written(paths) {
  let states;
  await env.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    states = await Promise.all(paths.map(async (path) => (await getDoc(doc(db, path))).data()?.state));
  });
  return states;
}

async function verify(revision, status) {
  await env.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    assert.equal((await getDoc(doc(db, epochPath))).data()?.revision, revision);
    assert.equal((await getDoc(doc(db, "designs", id))).data()?.status, status);
  });
}

try {
  await seed();
  await assertFails(getDoc(doc(owner, epochPath)));
  await assertFails(getDoc(doc(guest, epochPath)));
  await assertFails(pair(owner, "publish", { withDesign: false }));
  await assertFails(pair(neighbor, "publish"));
  await assertFails(pair(guest, "publish"));
  await assertFails(pair(owner, "publish", { marker: { design: uid + "_2" } }));
  await assertFails(pair(owner, "publish", { marker: { action: "restore" } }));
  await assertFails(pair(owner, "publish", { marker: { revision: increment(2) } }));
  await assertFails(pair(owner, "publish", { marker: { epoch: "b".repeat(64) } }));
  await assertFails(pair(owner, "publish", { marker: { media: "must not be recorded" } }));
  await assertFails(pair(owner, "publish", { canonical: { ownerUid: "synthetic_neighbor" } }));
  await verify(0, "draft");

  await assertSucceeds(pair(owner, "publish"));
  await verify(1, "published");
  await assertFails(pair(owner, "publish"));
  await assertSucceeds(pair(owner, "hide"));
  await verify(2, "hidden");
  await assertSucceeds(pair(owner, "restore"));
  await verify(3, "published");
  await assertSucceeds(pair(owner, "hide"));
  await verify(4, "hidden");

  await seed({ initial: false });
  await assertFails(pair(owner, "publish"));
  await assertFails(setDoc(doc(owner, epochPath), { schema: 1, epoch, revision: 0 }));
  await verify(undefined, "draft");

  await seed({ blocked: true });
  await assertFails(pair(owner, "publish"));
  await verify(0, "draft");

  // Backward-compatible staged review: this old mutation remains allowed.
  // Do NOT enable a materialized ready reader while it is possible.
  await seed();
  await assertSucceeds(updateDoc(doc(owner, "designs", id), { status: "published", updatedAt: serverTimestamp() }));
  await verify(0, "published");
  await seed({ state: "published" });
  await assertFails(accountPair(neighbor, true));
  await assertFails(accountPair(owner, true, { vector: false }));
  await assertFails(accountPair(owner, true, { expert: false }));
  await assertFails(accountPair(owner, true, { vector: false, expert: false, slot: false }));
  await assertFails(accountPair(owner, true, { action: "account-restore" }));
  await verify(0, "published");
  await assertSucceeds(accountPair(owner, true));
  assert.deepEqual(await written([vectorOwner, expertOwner]), ["hidden", "hidden"]);
  await verify(1, "account_hidden");
  await assertFails(accountPair(owner, true));
  await assertSucceeds(accountPair(owner, false));
  assert.deepEqual(await written([vectorOwner, expertOwner]), ["visible", "visible"]);
  await verify(2, "published");

  await seed({ state: "published", attributed: false });
  await assertFails(accountPair(owner, true));
  await verify(0, "published");

  // Intake is deliberately not gated by writer availability or email verification.
  await seed({ state: "published", blocked: true });
  await assertFails(erasurePair(staleOwner));
  await assertFails(erasurePair(guest));
  await assertFails(erasurePair(erasedOwner, { targetOwner: "synthetic_neighbor" }));
  await assertFails(erasurePair(erasedOwner, { receiptState: "verified_deleted" }));
  for (const omit of [vectorErasure, expertOwner, eraseOperation, eraseReceipt]) {
    await assertFails(erasurePair(erasedOwner, { omit }));
  }
  await verify(0, "published");
  assert.deepEqual(await written([vectorErasure, expertOwner, eraseOperation, eraseReceipt]),
    [undefined, undefined, undefined, undefined]);
  await assertSucceeds(erasurePair(erasedOwner));
  assert.deepEqual(await written([vectorErasure, expertOwner, eraseOperation, eraseReceipt]),
    ["erasing", "erasing", "preparing", "in_process"]);
  await verify(1, "published"); // the erasure gates fence access before cleanup
  await assertFails(erasurePair(erasedOwner));
  await assertFails(accountPair(owner, false));
} finally {
  await env.cleanup();
}
