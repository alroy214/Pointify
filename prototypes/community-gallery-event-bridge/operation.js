"use strict";
const {PROJECT, SOURCE, WORKFLOW_URL} = require("./bridge");
const ID = /^[a-f0-9]{64}$/;
const REV = /^(?:0|[1-9][0-9]{0,15})$/;
const PATH = /^documents\/communityGalleryOperations\/([a-f0-9]{64})$/;
const ACTIONS = new Set(["publish","hide","delete","restore"]);

function operation(data, expected) {
    if (!data || Object.keys(data).sort().join(",") !== "action,generation,operationId,readyRevision,schema,state" ||
        data.schema !== 1 || data.operationId !== expected || !ID.test(expected) ||
        typeof data.generation !== "string" || !ID.test(data.generation) || !ACTIONS.has(data.action)) return null;
    if (data.state === "ready") {
        if (typeof data.readyRevision !== "string" || !REV.test(data.readyRevision) || data.readyRevision === "0") return null;
    } else if (!["requested","superseded","aborted"].includes(data.state) || data.readyRevision !== null) return null;
    return data;
}

function operationNotice(event) {
    if (!event || event.specversion !== "1.0" || event.project !== PROJECT || event.source !== SOURCE ||
        event.database !== "(default)" || event.type !== "google.cloud.firestore.document.v1.written" ||
        typeof event.subject !== "string") return null;
    const match = PATH.exec(event.subject);
    if (!match || !event.data?.after?.exists) return null;
    const before = event.data.before?.exists ? operation(event.data.before.data(), match[1]) : null;
    const after = operation(event.data.after.data(), match[1]);
    if (!after || (event.data.before?.exists && !before)) return null;
    if (!before && after.state === "requested") return after.operationId;
    if (before?.state === "requested" && after.state === "ready" &&
        before.generation === after.generation && before.action === after.action) return after.operationId;
    return null;
}

async function dispatchOperation(token, id, send = fetch) {
    if (typeof id !== "string" || !ID.test(id) || typeof token !== "string" || !/^[A-Za-z0-9._-]{20,1024}$/.test(token)) {
        throw new Error("Invalid Preview operation dispatch.");
    }
    try {
        const response = await send(WORKFLOW_URL, {
            method: "POST", redirect: "error", signal: AbortSignal.timeout(12_000),
            headers: {Authorization: "Bearer " + token, Accept: "application/vnd.github+json",
                "Content-Type":"application/json", "X-GitHub-Api-Version":"2022-11-28"},
            body: JSON.stringify({ref: "main", inputs: {gallery_operation: id}}),
        });
        if (response.status !== 200 && response.status !== 204) throw new Error();
    } catch {
        throw new Error("Exact Preview operation workflow dispatch failed.");
    }
}

module.exports = {operationNotice, dispatchOperation};
