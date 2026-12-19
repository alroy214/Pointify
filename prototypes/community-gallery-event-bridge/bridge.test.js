"use strict";
const assert = require("node:assert/strict");
const test = require("node:test");
const {PROJECT, SOURCE, WORKFLOW_URL, wakeKey, reserve, finish, sendFixedWorkflow, bridgeEvent} = require("./bridge");
const fresh = i => "11111111-1111-4111-8111-" + String(i).padStart(12,"0");
function event(id = "new", extra = {}) {
    return {id, project: PROJECT, source: SOURCE, database: "(default)", specversion: "1.0",
        type: "google.cloud.firestore.document.v1.written", subject: "documents/designs/FakeOwner_2", ...extra};
}

test("duplicate and late events ignore current/previous event payload and never accept private or projection paths", () => {
    const privatePayload = {get oldValue() { throw new Error("read private payload"); }};
    assert.equal(wakeKey(event("same", {data: privatePayload})), wakeKey(event("same", {data: {hidden: true}})));
    assert.equal(wakeKey(event("bad", {subject: "documents/communityGalleryImagePages/latest"})), null);
    assert.equal(wakeKey(event("bad", {database: "other"})), null);
    assert.equal(wakeKey(event("bad", {source: SOURCE.replace("preview", "prod")})), null);
    assert.ok(wakeKey(event("erase", {subject: "documents/communityAccountErasureOwnerFences/" + "A".repeat(64)})));
});

test("new event during a lease is recorded and an expired lease recovers without stale acknowledgment", () => {
    const a = reserve(undefined, wakeKey(event("first")), 100, fresh(1));
    const b = reserve(a.next, wakeKey(event("second")), 200, fresh(2));
    assert.equal(b.kind, "busy");
    const takeover = reserve(b.next, wakeKey(event("second")), 60_101, fresh(2));
    assert.equal(takeover.claimed.target, 2);
    const stale = finish(takeover.next, a.claimed, true);
    assert.equal(stale.next.dispatched, 0);
    assert.equal(finish(stale.next, takeover.claimed, true).next.dispatched, 2);
});

test("dispatch uses fixed existing main workflow with no user-derived data", async () => {
    await sendFixedWorkflow("A".repeat(80), async (url, request) => {
        assert.equal(url, WORKFLOW_URL);
        assert.equal(request.redirect, "error");
        assert.deepEqual(JSON.parse(request.body), {ref: "main"});
        return {status: 204};
    });
    await assert.rejects(sendFixedWorkflow("A".repeat(80), async () => ({status: 403})),
        /dispatch not accepted/);
});

test("failed send leaves dirty; successful retry dispatches once and duplicates stop", async () => {
    let ledger, sends = 0, seq = 0;
    const args = {
        event: event(),
        mutate: async update => { const r = update(ledger); ledger = r.next; return r; },
        nonce: () => fresh(++seq), now: () => 5,
        dispatch: async () => { if (++sends === 1) throw new Error("bad"); },
    };
    await assert.rejects(bridgeEvent(args), /pending retry/);
    assert.equal(ledger.dispatched, 0);
    assert.equal(ledger.lease, null);
    await bridgeEvent(args);
    await bridgeEvent(args);
    assert.equal(ledger.dispatched, 1);
    assert.equal(sends, 2);
});
