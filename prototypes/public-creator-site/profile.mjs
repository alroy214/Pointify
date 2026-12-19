const ORIGIN = "https://pointify-expert-preview.vercel.app";
const PATH = "/community/creator/";
const DOCUMENT = "projects/pointify-community-preview/databases/(default)/documents/publicCreatorCards/";
const ALIAS = /^[0-9a-f]{32}$/;
const MAX_SIZE = 16384;

export function exactAlias(href) {
    if (typeof href !== "string" || !href.startsWith(ORIGIN + PATH)) return null;
    const alias = href.slice((ORIGIN + PATH).length);
    return alias.length === 32 && ALIAS.test(alias) ? alias : null;
}

function exactKeys(value, keys) {
    return value !== null && typeof value === "object" && !Array.isArray(value) &&
        Object.keys(value).length === keys.length && keys.every(key => Object.hasOwn(value, key));
}

function checkedLabel(field) {
    if (!exactKeys(field, ["stringValue"])) return null;
    const value = field.stringValue;
    return typeof value === "string" && value.trim() && value.length <= 100 &&
        !/[\u0000-\u001f\u007f-\u009f]/.test(value) ? value : null;
}

export function publicCard(document, alias) {
    if (typeof alias !== "string" || alias.length !== 32 || !ALIAS.test(alias) ||
        document?.name !== DOCUMENT + alias ||
        !exactKeys(document.fields, ["alias", "name", "designs"]) ||
        checkedLabel(document.fields.alias) !== alias) return null;
    const name = checkedLabel(document.fields.name);
    const collection = document.fields.designs;
    if (!name || !exactKeys(collection, ["arrayValue"]) || !exactKeys(collection.arrayValue, ["values"])) return null;
    const values = collection.arrayValue.values;
    if (!Array.isArray(values) || values.length < 1 || values.length > 24) return null;
    const designs = values.map(checkedLabel);
    return designs.every(Boolean) ? { name, designs } : null;
}

export async function fetchPublicCard(alias, request = fetch) {
    if (typeof alias !== "string" || alias.length !== 32 || !ALIAS.test(alias)) return null;
    try {
        const response = await request("https://firestore.googleapis.com/v1/" + DOCUMENT + alias, {
            credentials: "omit", redirect: "error", cache: "no-store",
            headers: { Accept: "application/json" }, signal: AbortSignal.timeout(5000)
        });
        if (response.status !== 200 || response.headers.get("content-type")?.split(";")[0]?.trim() !==
            "application/json" || !response.body) return null;
        const reader = response.body.getReader();
        const decoder = new TextDecoder("utf-8", { fatal: true });
        let size = 0;
        let content = "";
        try {
            for (;;) {
                const { done, value } = await reader.read();
                if (done) break;
                size += value.byteLength;
                if (size > MAX_SIZE) return null;
                content += decoder.decode(value, { stream: true });
            }
            return publicCard(JSON.parse(content + decoder.decode()), alias);
        } finally {
            await reader.cancel().catch(() => {});
        }
    } catch {
        return null;
    }
}
