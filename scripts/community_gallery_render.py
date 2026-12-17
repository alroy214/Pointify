"""Render only the README gallery section from independently verified links.

This pure dry run does not query providers, attest visibility, write files, or publish.
A caller must separately prove current guest access and revocation before use.
"""

import re

BEGIN = "<!-- community-gallery:begin -->"
END = "<!-- community-gallery:end -->"
EXPERT_ORIGIN = "https://pointify-expert-preview-backup.onrender.com/api/expert/v2/"
ID = re.compile(r"[0-9a-f]{64}")


def render(readme: str, entries: list[tuple[str, str]]) -> str:
    """Return a dry-run README with at most three exact existing Expert link pairs."""
    if type(entries) is not list or len(entries) > 3:
        raise ValueError("An authoritative gallery selection is required")
    begin, end = re.compile(rf"^{re.escape(BEGIN)}$", re.M), re.compile(rf"^{re.escape(END)}$", re.M)
    starts, stops = list(begin.finditer(readme)), list(end.finditer(readme))
    if len(starts) != 1 or len(stops) != 1 or starts[0].end() >= stops[0].start():
        raise ValueError("README gallery markers are missing or ambiguous")
    rows, seen = [], set()
    for index, entry in enumerate(entries, 1):
        if type(entry) is not tuple or len(entry) != 2 or any(type(url) is not str for url in entry):
            raise ValueError("Unsupported gallery link pair")
        image, download = entry
        identifier = image.removeprefix(EXPERT_ORIGIN + "public/")
        if (not ID.fullmatch(identifier) or identifier in seen or
                image != EXPERT_ORIGIN + "public/" + identifier or
                download != EXPERT_ORIGIN + "gallery-download/" + identifier):
            raise ValueError("Preview and download must identify the same approved cursor")
        seen.add(identifier)
        rows.append(f"| ![Community cursor {index}]({image}) | [Download {index}]({download}) |")
    if rows:
        contents = "\n".join(["| Preview | Pointify file |", "| --- | --- |", *rows])
    else:
        contents = "No community cursors are available to download."
    return readme[:starts[0].end()] + "\n" + contents + "\n" + readme[stops[0].start():]
