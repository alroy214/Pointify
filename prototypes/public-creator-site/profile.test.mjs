import test from "node:test";
import assert from "node:assert/strict";
import { exactAlias, fetchPublicCard, publicIndex, publicItem } from "./profile.mjs";

const alias = "0123456789abcdef0123456789abcdef";
const id = "1234567890abcdef0123456789abcdef";
const hidden = "3456789012abcdef0123456789abcdef";
const link = "https://pointify-expert-preview.vercel.app/community/creator/" + alias;
const host = "https://firestore.googleapis.com/v1/";
const path = "projects/pointify-community-preview/databases/(default)/documents/publicCreatorProfiles/" + alias;
const index = { name: path, fields: { alias: { stringValue: alias }, name: { stringValue: "Creator" },
    items: { arrayValue: { values: [{ stringValue: hidden }, { stringValue: id }] } } } };
const child = { name: path + "/items/" + id,
    fields: { id: { stringValue: id }, title: { stringValue: "Pointer 1" } } };
const json = value => new Response(JSON.stringify(value), { headers: { "content-type": "application/json" } });

test("exact canonical link and unrelated origins denied", () => {
    assert.equal(exactAlias(link), alias);
    for (const bad of [link + "?x=1", link + "\n", link + "/", link.replace("https:", "http:"),
        link.replace(".vercel.app/", ".vercel.app.evil.invalid/"), link.replace(alias, alias.toUpperCase())]) {
        assert.equal(exactAlias(bad), null);
    }
});
test("bounded opaque children and no private fields", () => {
    assert.deepEqual(publicIndex(index.fields, alias), { name: "Creator", ids: [hidden, id] });
    assert.equal(publicIndex({ ...index.fields, ownerUid: { stringValue: "private" } }, alias), null);
    assert.equal(publicIndex({ ...index.fields, items: { arrayValue: {
        values: [{ stringValue: id }, { stringValue: id }]
    } } }, alias), null);
    assert.equal(publicItem(child.fields, hidden), null);
});
test("revoked child skipped; no profile if all children are unavailable", async () => {
    const calls = [];
    const gateway = async (u, o) => {
        calls.push(u);
        assert.equal(o.credentials, "omit");
        assert.equal(o.redirect, "error");
        if (u === host + path) return json(index);
        return u === host + child.name ? json(child) : new Response("", { status: 403 });
    };
    assert.deepEqual(await fetchPublicCard(alias, gateway), { name: "Creator", designs: ["Pointer 1"] });
    assert.deepEqual(calls, [host + path, host + path + "/items/" + hidden, host + child.name]);
    const stale = async u => u === host + path ? json(index) : new Response("", { status: 404 });
    assert.equal(await fetchPublicCard(alias, stale), null);
    const foreign = async u => u === host + path ? json(index) : json({ ...child, name: child.name + "x" });
    assert.equal(await fetchPublicCard(alias, foreign), null);
});
