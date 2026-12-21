import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { readFile } from "node:fs/promises";
import { assertFails, assertSucceeds, initializeTestEnvironment } from "@firebase/rules-unit-testing";
import { deleteField, doc, getDoc, serverTimestamp, setDoc, updateDoc, writeBatch } from "firebase/firestore";

const projectId = "demo-pointify-regular-rules";
const host = process.env.FIRESTORE_EMULATOR_HOST;
assert.match(host ?? "", /^127\.0\.0\.1:([1-9][0-9]{1,4})$/);
assert.equal(process.env.GCLOUD_PROJECT, projectId);
const [fixture, fragment] = await Promise.all(
  ["fixture.rules", "first-publication.rules.inc"].map(p => readFile(p, "utf8")),
);
const activeSource = process.env.POINTIFY_EMULATOR_COMPOSITE;
const rules = activeSource
  ? await readFile(activeSource, "utf8")
  : fixture.replace("// FRAGMENT_MARKER", () => fragment);
assert.notEqual(rules, fixture);
if (activeSource) {
  const anchor = "  match /databases/{database}/documents {\n";
  const offset = rules.indexOf(anchor) + anchor.length;
  const inserted = "\n" + fragment.replace(/\n+$/, "") + "\n\n";
  assert.equal(rules.slice(offset, offset + inserted.length), inserted);
  const baseline = rules.slice(0, offset) + rules.slice(offset + inserted.length);
  assert.ok(new Set([
    "caf85cd3a34736e2183e2ae43ac083f75c3aba4da40a31cfc2a52da81ba14a7f",
    "f360c0ec1d9d5c9537856b956f484056e3b8fc0c504195904eb5c10c8a832ba9",
  ]).has(createHash("sha256").update(baseline).digest("hex")));
}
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
const incarnation = new Date("2026-12-01T00:00:00Z");
let fixtureGeneration = null;

async function seed({ generation = authTime * 1000 - 1000, hidden = false, erased = false } = {}) {
  fixtureGeneration = activeSource ? generation : null;
  await env.clearFirestore();
  await env.withSecurityRulesDisabled(async (context) => {
    const store = context.firestore();
    await setDoc(doc(store, "fixtureConfig/community"), { writesEnabled: true });
    if (activeSource) {
      await setDoc(doc(store, "config/community"), {
        enabled: true, writesEnabled: true, publicReadEnabled: true,
        requireVectorPublicationTimestamp: false,
      });
    }
    await setDoc(doc(store, "designs", id), {
      ownerUid: uid, slot: "1", status: "draft", version: 1, hasImage: false, createdAt: incarnation,
      title: "Synthetic pointer", description: "", category: "classic", rating: 0, updatedAt: incarnation,
      pointer: { shape: "Arrow", fill: -1, outline: -16777216, size: 24, stroke: 1, opacity: 1, x: 0, y: 0 },
    });
    if (generation !== null) {
      await setDoc(doc(store, "communityAccountErasureAccountGenerations", uid), { createdAtMs: generation });
    }
    if (hidden) await setDoc(doc(store, "fixtureHidden", uid), { hidden });
    if (erased) await setDoc(doc(store, "fixtureErasure", uid), { erased });
    if (activeSource && hidden) {
      await setDoc(doc(store, "communityVectorAccountVisibility", uid), { state: "hidden" });
    }
    if (activeSource && erased) {
      const key = createHash("sha256").update("pointify-preview-erasure:" + uid).digest("hex");
      await setDoc(doc(store, "communityAccountErasureOperations", key), { state: "requested" });
    }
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

function manualHide(store, prior, alter = {}) {
  const committedAt = serverTimestamp();
  return updateDoc(doc(store, "designs", id), {
    status: "hidden", updatedAt: committedAt,
    ownerManualHide: { prior, generationMs: fixtureGeneration, incarnation, hiddenAt: committedAt, ...alter },
  });
}

function manualRestore(store, prior, extra = {}) {
  return updateDoc(doc(store, "designs", id), {
    status: prior, updatedAt: serverTimestamp(), ownerManualHide: deleteField(), ...extra,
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

  // Existing draft hide/restore is not a publication and must not create a receipt.
  await seed();
  await assertSucceeds(manualHide(owner, "draft"));
  await assertFails(manualRestore(owner, "published"));
  await assertSucceeds(manualRestore(owner, "draft"));
  await assertSucceeds(publish(owner));

  // Initial publication remains the same incarnation across repeated reversible transitions.
  await assertFails(manualHide(neighbor, "published"));
  await assertFails(manualHide(owner, "published", { incarnation: new Date(0) }));
  for (let i = 0; i < 2; i++) {
    await assertSucceeds(manualHide(owner, "published"));
    await assertFails(manualRestore(owner, "draft"));
    await assertFails(manualRestore(owner, "published", { publishedAt: serverTimestamp() }));
    await assertSucceeds(manualRestore(owner, "published"));
  }
  await assertFails(publish(owner));
  await assertFails(getDoc(doc(owner, "regularGalleryHeads", id)));
  await env.withSecurityRulesDisabled(async ctx => {
    const store = ctx.firestore();
    const marker = (await getDoc(doc(store, "designs", id))).data();
    const head = (await getDoc(doc(store, "regularGalleryHeads", id))).data();
    assert.equal(marker.status, "published");
    assert.ok(marker.publishedAt.isEqual(head.committedAt));
    assert.ok(marker.createdAt.toDate().getTime() === incarnation.getTime());
    assert.equal(head.operationId, "b".repeat(64));
  });
  console.log(activeSource
    ? "Synthetic document cases passed against the composed Rules, emulator only."
    : "Synthetic isolated Rules cases passed; no live composite Rules coverage.");
} finally {
  await env.cleanup();
}
