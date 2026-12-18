"""Anonymous, bounded Vector reads for Pointify's existing Preview gateway."""
from hashlib import sha256
import json
import re
from urllib.error import HTTPError
from urllib.request import HTTPRedirectHandler, Request, build_opener

from firestore_server import decode_fields
from vector_gallery_media import Unavailable as InvalidVector, vector_profile

PROJECT = "pointify-community-preview"
DOCUMENTS = f"projects/{PROJECT}/databases/(default)/documents"
ROOT = "https://firestore.googleapis.com/v1/" + DOCUMENTS
PAGE_SIZE = 12
MAX_PAGES = 3
DESIGN = re.compile(r"[A-Za-z0-9_-]{1,128}_(?:[1-9]|10)")
MAX_RESPONSE = 65536

class CatalogUnavailable(Exception):
    pass

class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None

def request(suffix, payload=None, *, exact=False):
    kwargs = {}
    if payload is not None:
        kwargs["data"] = json.dumps(payload, separators=(",", ":")).encode()
    req = Request(ROOT + suffix, headers={"Accept": "application/json", "Content-Type": "application/json",
                  "Cache-Control": "no-cache"}, **kwargs)
    try:
        with build_opener(NoRedirect()).open(req, timeout=4) as response:
            if response.status != 200 or response.headers.get_content_type() != "application/json":
                raise CatalogUnavailable()
            body = response.read(MAX_RESPONSE + 1)
            if len(body) > MAX_RESPONSE:
                raise CatalogUnavailable()
            return json.loads(body)
    except HTTPError as error:
        if exact and error.code in (403, 404):
            return None
        raise CatalogUnavailable() from None
    except (OSError, ValueError):
        raise CatalogUnavailable() from None

def latest_vector(timestamp, get=request, *, include_profile=False):
    # Listing is not authority: each candidate must also pass an exact
    # credential-free GET, whose rules check owner visibility and erasure.
    previous, after, selected = None, None, []
    prefix = DOCUMENTS + "/designs/"
    for _ in range(MAX_PAGES):
        query = {
            "from": [{"collectionId": "designs"}],
            "select": {"fields": [{"fieldPath": "publishedAt"}]},
            "where": {"fieldFilter": {"field": {"fieldPath": "status"}, "op": "EQUAL",
                                     "value": {"stringValue": "published"}}},
            "orderBy": [{"field": {"fieldPath": key}, "direction": "DESCENDING"}
                        for key in ("publishedAt", "__name__")],
            "limit": PAGE_SIZE,
        }
        if after is not None:
            query["startAt"] = {"values": after, "before": False}
        rows = get(":runQuery", {"structuredQuery": query})
        if type(rows) is not list or not rows or len(rows) > PAGE_SIZE + 1:
            raise CatalogUnavailable()
        count = 0
        for index, row in enumerate(rows):
            document = row.get("document")
            if document is None:
                if index != len(rows) - 1 or not (row.get("readTime") or row.get("done") is True):
                    raise CatalogUnavailable()
                continue
            name = document["name"]
            doc_id = name.removeprefix(prefix)
            if name != prefix + doc_id or not DESIGN.fullmatch(doc_id):
                raise CatalogUnavailable()
            raw_time = decode_fields(document["fields"])["publishedAt"]
            published = timestamp(raw_time)
            key = published, name
            if previous is not None and key >= previous:
                raise CatalogUnavailable()
            previous = key
            after = [{"timestampValue": raw_time.value}, {"referenceValue": name}]
            count += 1
            current = get("/designs/" + doc_id, exact=True)
            if current is None:
                continue
            if current.get("name") != name:
                raise CatalogUnavailable()
            data = decode_fields(current.get("fields", {}))
            if data.get("status") != "published" or data.get("version") != 1 or data.get("hasImage") is not False:
                continue
            if timestamp(data.get("publishedAt")) != published:
                # Reused/restored slot raced the query. Never substitute a different revision.
                raise CatalogUnavailable()
            public_id = sha256(("pointify-gallery-vector-v1\n" + name + "\n" + published).encode()).hexdigest()
            try:
                profile = vector_profile(data, owner_visible=True)
            except InvalidVector:
                continue
            result = {"id": public_id, "publishedAt": published}
            if include_profile:
                result["profile"] = profile
            selected.append(result)
            if len(selected) == 3:
                return selected
        if count < PAGE_SIZE:
            return selected
    raise CatalogUnavailable()
