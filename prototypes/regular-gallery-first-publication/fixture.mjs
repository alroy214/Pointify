import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { assertFails, assertSucceeds, initializeTestEnvironment } from "@firebase/rules-unit-testing";
import { collection, doc, getDoc, getDocs, runTransaction, serverTimestamp, setDoc, updateDoc, writeBatch } from "firebase/firestore";

const projectId = "demo-pointify-regular-rules";
const host = process.env.FIRESTORE_EMULATOR_HOST;
assert.match(host ?? "", /^127\.0\.0\.1:([1-9][0-9]{1,4})$/);
assert.equal(process.env.GCLOUD_PROJECT, projectId);
const [fixture, fragment] = await Promise.all(
  ["fixture.rules", "first-publication.rules.inc"].map(p => readFile(p, "utf8")),
);
const rules = fixture.replace("// FRAGMENT_MARKER", () => fragment);
assert.notEqual(rules, fixture);
const env = await initializeTestEnvironment({ projectId, firestore: { rules } });
const uid = "synthetic_owner";
const id = uid + "_1";
const authTime = Math.floor(Date.now() / 1000) - 60;
const owner = env.authenticatedContext(uid, { email_verified: true, auth_time: authTime }).firestore();
const neighbor = env.authenticatedContext("synthetic_neighbor", {
  email_verified: true, auth_time: authTime,
}).firestore();
const unverified = env.authenticatedContext(uid, { email_verified: false, auth_time: authTime }).firestore();
const guest = env.unauthenticatedContext().firestore();

async function seed({ generation = authTime * 1000 - 1000, hidden = false, erased = false, hideEnabled = false } = {}) {
  await env.clearFirestore();
  await env.withSecurityRulesDisabled(async (context) => {
    const store = context.firestore();
    await setDoc(doc(store, "fixtureConfig/community"), { writesEnabled: true, regularHideEnabled: hideEnabled });
    await setDoc(doc(store, "designs", id), {
      ownerUid: uid, slot: "1", status: "draft", version: 1, hasImage: false,
    });
    if (generation !== null) {
      await setDoc(doc(store, "communityAccountErasureAccountGenerations", uid), { createdAtMs: generation });
    }
    if (hidden) await setDoc(doc(store, "fixtureHidden", uid), { hidden });
    if (erased) await setDoc(doc(store, "fixtureErasure", uid), { erased });
  });
}

function publish(store, { head = true, receipt = true, marker = true, duplicate = false, poison = false } = {}) {
  const batch = writeBatch(store);
  const operationId = "b".repeat(64);
  const committedAt = serverTimestamp();
  const headData = { schema: 1, operationId, committedAt };
  const receiptData = { ...headData, action: "publish", designId: id };
  if (marker) batch.update(doc(store, "designs", id), { status: "published", updatedAt: committedAt, publishedAt: committedAt });
  if (head) batch.set(doc(store, "regularGalleryHeads", id), headData);
  if (receipt) batch.set(doc(store, "regularGalleryOperations", operationId), poison ? { ...receiptData, extra: true } : receiptData);
  if (duplicate) {
    const other = "c".repeat(64);
    batch.set(doc(store, "regularGalleryOperations", other), { ...receiptData, operationId: other });
  }
  return batch.commit();
}

const publicationId = "b".repeat(64);
const headRef = store => doc(store, "regularGalleryHeads", id);
const hideRef = (store, key = publicationId) => doc(store, "regularGalleryHideOperations", key);

async function hide(store, { paired = true, writeId = publicationId, alter = {} } = {}) {
  return runTransaction(store, async tx => {
    const markerRef = doc(store, "designs", id);
    const marker = await tx.get(markerRef);
    const head = await tx.get(headRef(store));
    const committedAt = serverTimestamp();
    if (paired) tx.update(markerRef, { status: "hidden", updatedAt: committedAt });
    tx.set(hideRef(store, writeId), {
      schema: 1, designId: id, publicationOperationId: head.data().operationId,
      publishedAt: marker.data().publishedAt, action: "hide", committedAt, ...alter,
    });
  });
}

try {
  await seed();
  await assertSucceeds(publish(owner));
  await assertFails(publish(owner));
  await assertFails(getDoc(doc(owner, "regularGalleryHeads", id)));
  await assertFails(getDoc(doc(guest, "regularGalleryOperations", "b".repeat(64))));
  await assertFails(updateDoc(doc(owner, "regularGalleryHeads", id), { schema: 2 }));
  await assertFails(updateDoc(doc(owner, "regularGalleryOperations", "b".repeat(64)), { schema: 2 }));

  for (const change of [{ head: false }, { receipt: false }, { marker: false }, { duplicate: true }, { poison: true }]) {
    await seed();
    await assertFails(publish(owner, change));
  }
  for (const store of [neighbor, unverified, guest]) {
    await seed();
    await assertFails(publish(store));
  }
  for (const options of [{ generation: null }, { generation: authTime * 1000 + 1 }, { hidden: true }, { erased: true }]) {
    await seed(options);
    await assertFails(publish(owner));
  }
  await seed();
  await assertSucceeds(updateDoc(doc(owner, "designs", id), { status: "published", updatedAt: serverTimestamp() }));

  await seed({ hideEnabled: true });
  await assertSucceeds(publish(owner));
  await assertSucceeds(getDoc(headRef(owner)));
  for (const store of [neighbor, unverified, guest]) await assertFails(getDoc(headRef(store)));
  await assertFails(getDocs(collection(owner, "regularGalleryHeads")));
  await assertFails(getDoc(doc(owner, "regularGalleryOperations", publicationId)));

  for (const attempt of [
    { paired: false },
    { writeId: "c".repeat(64) },
    { alter: { designId: uid + "_2" } },
    { alter: { publishedAt: new Date(0) } },
    { alter: { other: true } },
  ]) await assertFails(hide(owner, attempt));

  for (const path of ["fixtureErasure", "fixtureHidden", "communityAccountErasureAccountGenerations"]) {
    await seed({ hideEnabled: true });
    await assertSucceeds(publish(owner));
    await env.withSecurityRulesDisabled(async ctx => {
      await setDoc(doc(ctx.firestore(), path, uid), { createdAtMs: Date.now() + 10000 });
    });
    await assertFails(getDoc(headRef(owner)));
    await assertFails(hide(owner));
  }

  await seed({ hideEnabled: true });
  await assertSucceeds(publish(owner));
  await env.withSecurityRulesDisabled(async ctx => {
    await updateDoc(doc(ctx.firestore(), "designs", id), { updatedAt: new Date(0) });
  });
  await assertFails(hide(owner));

  await seed({ hideEnabled: true });
  await assertSucceeds(publish(owner));
  await assertSucceeds(hide(owner));
  await assertFails(getDoc(hideRef(owner)));
  await assertFails(hide(owner));
  await seed();
  await assertSucceeds(publish(owner));
  await assertFails(hide(owner));
  await assertSucceeds(updateDoc(doc(owner, "designs", id), { status: "hidden", updatedAt: serverTimestamp() }));
  console.log("Synthetic isolated Rules cases passed; no live composite Rules coverage.");
} finally {
  await env.cleanup();
}
