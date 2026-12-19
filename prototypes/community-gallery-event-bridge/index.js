"use strict";
const { onDocumentWritten } = require("firebase-functions/v2/firestore");
const { defineBoolean, defineSecret, defineString } = require("firebase-functions/params");
const { initializeApp } = require("firebase-admin/app");
const { getFirestore } = require("firebase-admin/firestore");
const { PROJECT, LEDGER_PATH, bridgeEvent, sendFixedWorkflow } = require("./bridge");
const { operationNotice, dispatchOperation } = require("./operation");

const ENABLED = defineBoolean("POINTIFY_PREVIEW_GALLERY_EVENT_BRIDGE_ENABLED", {default: false});
const PARALLEL = defineBoolean("POINTIFY_PREVIEW_GALLERY_PARALLEL_OPERATIONS_ENABLED", {default: false});
const TOKEN = defineSecret("POINTIFY_PREVIEW_GALLERY_WORKFLOW_DISPATCH_TOKEN");
const SERVICE = defineString("POINTIFY_PREVIEW_GALLERY_BRIDGE_SERVICE_ACCOUNT");
const REGION = defineString("POINTIFY_PREVIEW_GALLERY_BRIDGE_REGION");
let previewDb;

function visiblePublished(snapshot) {
    if (!snapshot?.exists || snapshot.get("status") !== "published") return false;
    const marker = snapshot.get("publicationVisibility");
    return marker === undefined || marker === "visible";
}

function scopedListener(collection) {
    return onDocumentWritten({
        document: collection + "/{id}", database: "(default)", retry: true,
        region: REGION, serviceAccount: SERVICE, secrets: [TOKEN],
        timeoutSeconds: 45, maxInstances: 1, minInstances: 0, concurrency: 1,
    }, async event => {
        if (!ENABLED.value() || process.env.FUNCTIONS_EMULATOR === "true" ||
            process.env.FIRESTORE_EMULATOR_HOST || event.project !== PROJECT || event.database !== "(default)") return;
        if (!/^[a-z][a-z0-9-]{4,29}@pointify-community-preview\.iam\.gserviceaccount\.com$/.test(SERVICE.value())) {
            throw new Error("Expected separately approved Preview bridge identity.");
        }
        if ((collection === "designs" || collection === "expertV2PublicMedia") &&
            !visiblePublished(event.data?.before) && !visiblePublished(event.data?.after)) return;
        if (!previewDb) previewDb = getFirestore(initializeApp({projectId: PROJECT}, "preview-gallery-bridge"));
        const ledger = previewDb.doc(LEDGER_PATH);
        return bridgeEvent({
            event,
            mutate: update => previewDb.runTransaction(async tx => {
                const previous = await tx.get(ledger);
                const before = previous.exists ? previous.data() : undefined;
                const result = update(before);
                if (result.next !== before) tx.set(ledger, result.next);
                return result;
            }),
            dispatch: () => sendFixedWorkflow(TOKEN.value()),
        });
    });
}

exports.galleryVectorWake = scopedListener("designs");
exports.galleryExpertWake = scopedListener("expertV2PublicMedia");
exports.galleryVectorAccountWake = scopedListener("communityVectorAccountVisibility");
exports.galleryVectorOwnerWake = scopedListener("communityVectorOwnerVisibility");
exports.galleryExpertOwnerWake = scopedListener("communityAccountVisibility");
exports.galleryAccountGenerationWake = scopedListener("communityAccountErasureAccountGenerations");
exports.galleryErasureOperationWake = scopedListener("communityAccountErasureOperations");
exports.galleryErasureFenceWake = scopedListener("communityAccountErasureOwnerFences");

exports.galleryExactOperationWake = onDocumentWritten({
    document: "communityGalleryOperations/{id}", database: "(default)", retry: true,
    region: REGION, serviceAccount: SERVICE, secrets: [TOKEN],
    timeoutSeconds: 30, maxInstances: 1, minInstances: 0, concurrency: 1,
}, async event => {
    if (!ENABLED.value() || !PARALLEL.value() || process.env.FUNCTIONS_EMULATOR === "true" ||
        process.env.FIRESTORE_EMULATOR_HOST || event.project !== PROJECT || event.database !== "(default)") return;
    if (!/^[a-z][a-z0-9-]{4,29}@pointify-community-preview\.iam\.gserviceaccount\.com$/.test(SERVICE.value())) {
        throw new Error("Expected separately approved Preview bridge identity.");
    }
    const id = operationNotice(event);
    if (id) await dispatchOperation(TOKEN.value(), id);
});
