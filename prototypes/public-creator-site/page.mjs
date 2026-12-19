import { exactAlias, exactBrowserAlias, fetchPublicCard } from "./profile.mjs";

const alias = exactAlias(location.href) ?? exactBrowserAlias(location.href);
const profile = alias ? await fetchPublicCard(alias) : null;
const status = document.getElementById("status");
if (!profile) {
    status.textContent = "This creator profile is not available.";
} else {
    document.getElementById("title").textContent = profile.name;
    status.textContent = "Published cursors";
    const list = document.getElementById("designs");
    for (const title of profile.designs) {
        const item = document.createElement("li");
        item.textContent = title;
        list.append(item);
    }
}
