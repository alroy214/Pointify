import test from "node:test";
import assert from "node:assert/strict";
import { exactAlias, fetchPublicCard, publicCard } from "./profile.mjs";

const alias = "0123456789abcdef0123456789abcdef";
const link = "https://pointify-expert-preview.vercel.app/community/creator/" + alias;
const doc = {
    name: "projects/pointify-community-preview/databases/(default)/documents/publicCreatorCards/" + alias,
    fields: {
        alias: { stringValue: alias },
        name: { stringValue: "Creator" },
        designs: { arrayValue: { values: [{ stringValue: "Unicorn" }] } }
    }
};
test("exact canonical link, not host/encoding/query variants", () => {
    assert.equal(exactAlias(link), alias);
    for (const bad of [link + "?x=1", link + "\n", link + "/", link.replace("https:", "http:"),
        link.replace(".vercel.app/", ".vercel.app.evil.invalid/"), link.replace(alias, alias.toUpperCase())]) {
        assert.equal(exactAlias(bad), null);
    }
});
test("accept only the exact bounded guest document without private fields", () => {
    assert.deepEqual(publicCard(doc, alias), { name: "Creator", designs: ["Unicorn"] });
    assert.equal(publicCard({ ...doc, name: doc.name + "a" }, alias), null);
    assert.equal(publicCard({ ...doc, fields: { ...doc.fields, ownerUid: { stringValue: "private" } } }, alias), null);
    assert.equal(publicCard({ ...doc, fields: { ...doc.fields, name: { stringValue: "bad\u0000" } } }, alias), null);
});
test("anonymous one-document request; hidden/missing/invalid response fails closed", async () => {
    let url;
    let options;
    const gateway = async (u, o) => {
        url = u;
        options = o;
        return new Response(JSON.stringify(doc), { headers: { "content-type": "application/json" } });
    };
    assert.deepEqual(await fetchPublicCard(alias, gateway), { name: "Creator", designs: ["Unicorn"] });
    assert.equal(url, "https://firestore.googleapis.com/v1/" + doc.name);
    assert.equal(options.credentials, "omit");
    assert.equal(options.redirect, "error");
    for (const status of [403, 404, 503]) {
        assert.equal(await fetchPublicCard(alias, async () => new Response("", { status })), null);
    }
    assert.equal(await fetchPublicCard(alias + "/", () => { throw new Error("Must not send"); }), null);
});
