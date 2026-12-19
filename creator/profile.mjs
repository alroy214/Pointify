const ORIGIN = "https://pointify-expert-preview.vercel.app";
const PATH = "/community/creator/";
const GITHUB_PAGE = "https://alroy214.github.io/Pointify/creator/?creator=";
const DOCUMENT = "projects/pointify-community-preview/databases/(default)/documents/publicCreatorProfiles/";
const ALIAS = /^[0-9a-f]{32}$/;
const MAX_SIZE = 16384;

export function exactAlias(href) {
    if (typeof href !== "string" || !href.startsWith(ORIGIN + PATH)) return null;
    const alias = href.slice((ORIGIN + PATH).length);
    return alias.length === 32 && ALIAS.test(alias) ? alias : null;
}

export function exactBrowserAlias(href) {
    if (typeof href !== "string" || !href.startsWith(GITHUB_PAGE)) return null;
    const alias = href.slice(GITHUB_PAGE.length);
    return opaque(alias) ? alias : null;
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

function opaque(id) {
    return typeof id === "string" && id.length === 32 && ALIAS.test(id);
}

export function publicIndex(fields, alias) {
    if (!opaque(alias) || !exactKeys(fields, ["alias", "name", "items"]) ||
        checkedLabel(fields.alias) !== alias) return null;
    const name = checkedLabel(fields.name);
    const collection = fields.items;
    if (!name || !exactKeys(collection, ["arrayValue"]) || !exactKeys(collection.arrayValue, ["values"])) return null;
    const values = collection.arrayValue.values;
    if (!Array.isArray(values) || values.length < 1 || values.length > 2) return null;
    const ids = values.map(checkedLabel);
    return ids.every(opaque) && new Set(ids).size === ids.length ? { name, ids } : null;
}

export function publicItem(fields, id) {
    return opaque(id) && exactKeys(fields, ["id", "title"]) && checkedLabel(fields.id) === id ?
        checkedLabel(fields.title) : null;
}

async function readDocument(path, request) {
    try {
        const response = await request("https://firestore.googleapis.com/v1/" + path, {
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
            const document = JSON.parse(content + decoder.decode());
            return document?.name === path ? document.fields : null;
        } finally {
            await reader.cancel().catch(() => {});
        }
    } catch {
        return null;
    }
}

export async function fetchPublicCard(alias, request = fetch) {
    if (!opaque(alias)) return null;
    const path = DOCUMENT + alias;
    const index = publicIndex(await readDocument(path, request), alias);
    if (!index) return null;
    const labels = await Promise.all(index.ids.map(async id =>
        publicItem(await readDocument(path + "/items/" + id, request), id)));
    const designs = labels.filter(label => label !== null);
    return designs.length > 0 ? { name: index.name, designs } : null;
}
