"""Refresh only the public README listing; fetch metadata, never user media."""
import datetime as dt
import json
from pathlib import Path
import re
import urllib.error
import urllib.request

ORIGIN = "https://pointify-expert-preview-backup.onrender.com"
GALLERY = ORIGIN + "/api/expert/v2/gallery"
BEGIN = "<!-- community-gallery:begin -->"
END = "<!-- community-gallery:end -->"
LIMIT = 8192
# Allow the existing origin to wake up without weakening catalog validation.
CATALOG_TIMEOUT_SECONDS = 25
ID = re.compile(r"[0-9a-f]{64}")
STAMP = re.compile(r"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z")


class InvalidGallery(ValueError):
    pass


class NoRedirect(urllib.request.HTTPRedirectHandler):

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        raise InvalidGallery("Unexpected redirect")


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise InvalidGallery("Duplicate JSON field")
        result[key] = value
    return result


def publication_time(value):
    if type(value) is not str or not STAMP.fullmatch(value):
        raise InvalidGallery("Invalid publication time")
    second = dt.datetime.strptime(value[:19], "%Y-%m-%dT%H:%M:%S")
    return second, value[20:-1].ljust(9, "0") if value[19] == "." else "000000000"


def parse_catalog(raw, *, now):
    if len(raw) > LIMIT:
        raise InvalidGallery("Catalog too large")
    obj = json.loads(raw, object_pairs_hook=unique_object)
    if type(obj) is not dict or set(obj) != {"items"}:
        raise InvalidGallery("Invalid catalog shape")
    rows = obj["items"]
    if type(rows) is not list or len(rows) > 3:
        raise InvalidGallery("Invalid catalog count")
    ids = set()
    previous = None
    result = []
    upper = publication_time(now.isoformat().replace("+00:00", "Z"))
    for entry in rows:
        if type(entry) is not dict or set(entry) != {"id", "type", "publishedAt"}:
            raise InvalidGallery("Invalid catalog entry")
        ident, kind = entry["id"], entry["type"]
        if (type(ident) is not str or not ID.fullmatch(ident) or ident in ids
                or type(kind) is not str or kind not in ("vector", "expert")):
            raise InvalidGallery("Invalid public identifier")
        published = publication_time(entry["publishedAt"])
        if published > upper or (previous is not None and published > previous):
            raise InvalidGallery("Invalid publication order")
        ids.add(ident)
        previous = published
        result.append((ident, kind))
    return result


def update_readme(original, rows, *, refreshed_at):
    if original.count(BEGIN) != 1 or original.count(END) != 1:
        raise InvalidGallery("Expected one pair of README markers")
    left, sep, remainder = original.partition(BEGIN + "\n")
    if not sep or ("\n" + END) in left or not remainder.endswith("\n") or END not in remainder:
        raise InvalidGallery("Invalid README marker order")
    inner, _, right = remainder.partition(END)
    if inner and not inner.endswith("\n"):
        raise InvalidGallery("Expected an end marker on its own line")
    if not right.startswith("\n"):
        raise InvalidGallery("Expected a standalone end marker")
    stamp = refreshed_at.astimezone(dt.timezone.utc).isoformat(sep=" ", timespec="minutes")
    stamp = stamp.removesuffix("+00:00") + " UTC"
    entries = ["", "### Latest from the Community", "", f"Last updated: {stamp}", ""]
    if rows:
        for ix, (ident, kind) in enumerate(rows, 1):
            label = "Expert" if kind == "expert" else "Vector"
            entry = f"{GALLERY}/{ident}"
            entries.append(f"{ix}. **{label} cursor** · [Preview]({entry}/preview) · "
                           f"[Download .pointify]({entry}/download.pointify)")
    else:
        entries.append("No public Community cursors are available right now.")
    entries.append("")
    return left + BEGIN + "\n" + "\n".join(entries) + "\n" + END + right


def main():
    try:
        req = urllib.request.Request(
            GALLERY + "-catalog", headers={"Accept": "application/json", "Cache-Control": "no-cache"}
        )
        with urllib.request.build_opener(NoRedirect()).open(req, timeout=CATALOG_TIMEOUT_SECONDS) as response:
            if response.status != 200 or response.headers.get_content_type() != "application/json":
                raise InvalidGallery("Expected a JSON catalog")
            cache = response.headers.get("Cache-Control", "").lower()
            if "no-store" not in {option.strip() for option in cache.split(",")}:
                raise InvalidGallery("Catalog cannot be cached")
            raw_catalog = response.read(LIMIT + 1)
            refreshed_at = dt.datetime.now(dt.timezone.utc)
            rows = parse_catalog(raw_catalog, now=refreshed_at)
        readme = Path("README.md")
        before = readme.read_text(encoding="utf-8")
        after = update_readme(before, rows, refreshed_at=refreshed_at)
        if before != after:
            readme.write_text(after, encoding="utf-8")
        print(f"Community cursor listing refreshed: {len(rows)} public entries.")
    except urllib.error.HTTPError as error:
        routing = error.headers.get("x-render-routing", "") if error.headers is not None else ""
        # Only emit an allowlisted routing marker, never arbitrary headers, URLs or bodies.
        detail = " (Render: no-deploy)" if routing.casefold().strip() == "no-deploy" else ""
        raise SystemExit(f"Community catalog unavailable (HTTP {error.code}){detail}; README left unchanged.") from None
    except urllib.error.URLError as error:
        reason = type(error.reason).__name__ if isinstance(error.reason, OSError) else "network"
        raise SystemExit(f"Community catalog unavailable ({reason}); README left unchanged.") from None
    except (OSError, ValueError) as error:
        raise SystemExit(f"Community catalog unavailable ({type(error).__name__}); README left unchanged.") from None


if __name__ == "__main__":
    main()

