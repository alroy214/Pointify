"use strict";
const { createHash, randomUUID } = require("node:crypto");

const PROJECT = "pointify-community-preview";
const SOURCE = "//firestore.googleapis.com/projects/" + PROJECT + "/databases/(default)";
const WORKFLOW_URL = "https://api.github.com/repos/alroy214/Pointify/actions/workflows/community-gallery-hourly.yml/dispatches";
const LEDGER_PATH = "communityGalleryPrivateState/dispatchBridge";
const MAX_SEEN = 64;
const LEASE_MS = 60_000;
const UID = "[A-Za-z0-9_-]{1,128}";
const H = "[a-f0-9]{64}";
const SUBJECT = new RegExp("^documents/(?:designs/" + UID + "_(?:10|[1-9])|expertV2PublicMedia/" + H
    + "|(?:communityVectorAccountVisibility|communityVectorOwnerVisibility|communityAccountErasureAccountGenerations)/" + UID
    + "|communityAccountVisibility/" + H
    + "|(?:communityAccountErasureOperations|communityAccountErasureOwnerFences)/(?:[a-f0-9]{64}|[A-F0-9]{64}))$");
const DIGEST = /^[a-f0-9]{64}$/;
const NONCE = /^[a-f0-9-]{36}$/;
const EVENT_ID = /^[A-Za-z0-9_.:/=-]{1,256}$/;

function wakeKey(event) {
    if (!event || event.specversion !== "1.0" ||
        event.type !== "google.cloud.firestore.document.v1.written" ||
        event.source !== SOURCE || event.project !== PROJECT || event.database !== "(default)" ||
        typeof event.subject !== "string" || !SUBJECT.test(event.subject) ||
        typeof event.id !== "string" || !EVENT_ID.test(event.id)) return null;
    // Never read event.data, and never send even the opaque duplicate key to GitHub.
    return createHash("sha256").update("pointify-preview-gallery-wake-v1\n" + SOURCE + "\n" + event.id)
        .digest("hex");
}

function isInteger(n) {
    return Number.isSafeInteger(n) && n >= 0;
}

function checkedState(value) {
    if (value === undefined) return {schema: 1, revision: 0, dispatched: 0, seen: [], lease: null};
    if (!value || Object.keys(value).sort().join(",") !== "dispatched,lease,revision,schema,seen" ||
        value.schema !== 1 || !isInteger(value.revision) || !isInteger(value.dispatched) ||
        value.dispatched > value.revision || !Array.isArray(value.seen) || value.seen.length > MAX_SEEN ||
        new Set(value.seen).size !== value.seen.length ||
        value.seen.some(id => typeof id !== "string" || !DIGEST.test(id))) {
        throw new Error("Invalid Preview dispatch state.");
    }
    const lease = value.lease;
    if (lease !== null && (!lease || Object.keys(lease).sort().join(",") !== "expires,nonce,target" ||
        typeof lease.nonce !== "string" || !NONCE.test(lease.nonce) ||
        !isInteger(lease.expires) || !isInteger(lease.target) ||
        lease.target <= value.dispatched || lease.target > value.revision)) {
        throw new Error("Invalid Preview dispatch lease.");
    }
    return value;
}

function reserve(value, key, now, nonce) {
    const state = checkedState(value);
    if (!DIGEST.test(key) || !isInteger(now) || !NONCE.test(nonce)) throw new Error("Invalid wake.");
    const fresh = !state.seen.includes(key);
    const next = fresh ? {...state, revision: state.revision + 1,
        seen: [...state.seen, key].slice(-MAX_SEEN)} : state;
    if (!isInteger(next.revision)) throw new Error("Preview wake state saturated.");
    if (next.dispatched === next.revision) return {kind: "done", next};
    if (next.lease && next.lease.expires > now) return {kind: "busy", next};
    const claimed = {nonce, target: next.revision, expires: now + LEASE_MS};
    return {kind: "claimed", next: {...next, lease: claimed}, claimed};
}

function finish(value, claimed, accepted) {
    const state = checkedState(value);
    if (!state.lease || state.lease.nonce !== claimed.nonce || state.lease.target !== claimed.target) {
        return {next: state, pending: state.revision > state.dispatched};
    }
    const dispatched = accepted ? Math.max(state.dispatched, claimed.target) : state.dispatched;
    return {next: {...state, dispatched, lease: null}, pending: state.revision > dispatched};
}

async function sendFixedWorkflow(token, send = fetch) {
    if (typeof token !== "string" || !/^[A-Za-z0-9._-]{20,1024}$/.test(token)) {
        throw new Error("Preview GitHub credential unavailable.");
    }
    try {
        const response = await send(WORKFLOW_URL, {
            method: "POST", redirect: "error", signal: AbortSignal.timeout(12_000),
            headers: {
                Authorization: "Bearer " + token, Accept: "application/vnd.github+json",
                "Content-Type": "application/json", "X-GitHub-Api-Version": "2022-11-28",
            },
            body: JSON.stringify({ref: "main"}),
        });
        if (response.status !== 204 && response.status !== 200) throw new Error();
    } catch {
        // No token, upstream body, CloudEvent details or paths in logs.
        throw new Error("Preview GitHub dispatch not accepted; pending retry.");
    }
}

async function bridgeEvent({event, mutate, dispatch, now = Date.now, nonce = randomUUID}) {
    const key = wakeKey(event);
    if (!key) return;
    // One iteration is normally enough; coalesce the latest pending state once.
    for (let attempt = 0; attempt < 2; attempt++) {
        const stamp = now(), claimId = nonce();
        const result = await mutate(state => reserve(state, key, stamp, claimId));
        if (result.kind === "done") return;
        if (result.kind === "busy") throw new Error("Preview dispatch lease active; pending retry.");
        try {
            await dispatch();
        } catch {
            await mutate(state => finish(state, result.claimed, false));
            throw new Error("Preview GitHub dispatch not accepted; pending retry.");
        }
        const after = await mutate(state => finish(state, result.claimed, true));
        if (!after.pending) return;
    }
    throw new Error("Preview gallery wake remains pending.");
}

module.exports = {PROJECT, SOURCE, LEDGER_PATH, WORKFLOW_URL, reserve, finish, wakeKey, sendFixedWorkflow, bridgeEvent};
