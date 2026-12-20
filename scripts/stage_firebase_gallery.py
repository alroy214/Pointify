"""Stage the Preview README gallery privately; no publication or Firebase writes."""
import re
BEGIN = "<!-- community-gallery:begin -->"
END = "<!-- community-gallery:end -->"
FEATURED = ("Neon Edge", "Amethyst", "Phantom")
PROJECT = "pointify-community-preview"
ASSETS = "https://github.com/alroy214/Pointify/releases/download/community-gallery/"


# Account owner confirmed attribution for these exact three published mini
# gallery assets. A new or changed stem never inherits the displayed handle.
MINI_CREATOR = "[`pixel_mouse_6253`](docs/community-cursor-library/creators/pixel_mouse_6253/)"
MINI_CREATOR_STEMS = frozenset({
    "cursor-c257ce90c6e3e3ea34d8fb3ed01f5c8aba08475ece19909b736741241e3c72e3",
    "cursor-56f0aa59b06f5ba84cce6df9264c9c1b9d4c2b12542dc51fd2603ac18a118407",
    "cursor-6866a9ee8f1b561fbe46feadf6e38cc2077c1e8841f77ff278a4ca202b01c594",
})


def mini_creator_cells(stems):
    return [MINI_CREATOR if stem in MINI_CREATOR_STEMS else "" for stem in stems]


CANONICAL_PUBLIC_TITLE = re.compile(r"Pointer (?:[1-9]|10)", re.ASCII)


def approved_public_catalog_title(kind, title):
    if kind not in ("vector", "expert") or type(title) is not str:
        return False
    return title == {"vector": "Vector", "expert": "Expert"}[kind] or (
        kind == "vector" and bool(CANONICAL_PUBLIC_TITLE.fullmatch(title))
    )


def stage(readme, latest):
    if readme.count(BEGIN) != 1 or readme.count(END) != 1:
        raise ValueError("Invalid Community README markers")
    prefix, tail = readme.split(BEGIN)
    previous, suffix = tail.split(END) if END in tail else (None, None)
    if previous is None or "### Featured cursors" not in prefix:
        raise ValueError("Missing featured gallery context")
    header = "| " + " | ".join(f"**{name}**" for name in FEATURED) + " |"
    if header not in prefix.split("### Featured cursors", 1)[1]:
        raise ValueError("Unexpected featured gallery inventory")
    if len(latest) > 3:
        raise ValueError("Invalid Community selection")
    # Until a revocable guest origin is verified, preserve only the featured
    # assets in staged Markdown. IDs remain in the private structured plan.
    return {
        "featured": list(FEATURED),
        "community": latest,
        "packagedCount": sum(item.get("packaged") is True for item in latest),
        "guestLinksReady": False,
        "readme": prefix + BEGIN + "\n" + END + suffix,
    }
