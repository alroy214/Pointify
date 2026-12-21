import { exactBrowserAlias } from "./profile.mjs";

const gallery = "https://github.com/alroy214/Pointify/tree/main/docs/community-cursor-library";
const alias = exactBrowserAlias(location.href);
if (alias) {
    location.replace("https://alroy214.github.io/pointify-creator/?creator=" + alias);
} else {
    const status = document.getElementById("status");
    status.textContent = "This creator link is incomplete or invalid. ";
    const link = document.createElement("a");
    link.href = gallery;
    link.textContent = "Browse the public gallery";
    status.append(link);
}
