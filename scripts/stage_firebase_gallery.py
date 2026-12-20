"""Stage the Preview README gallery privately; no publication or Firebase writes."""
BEGIN = "<!-- community-gallery:begin -->"
END = "<!-- community-gallery:end -->"
FEATURED = ("Neon Edge", "Amethyst", "Phantom")
PROJECT = "pointify-community-preview"
ASSETS = "https://github.com/alroy214/Pointify/releases/download/community-gallery/"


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
