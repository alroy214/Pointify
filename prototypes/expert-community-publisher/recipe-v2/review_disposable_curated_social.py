"""Read-only curated, authored-social, and recipe-slot Preview census.

Only for an explicitly identified disposable owner on a small Preview cohort.
Reads design-root names only, never the contents of peers' designs or leaves.
The returned evidence is not a writer fence, a seal, or proof of deletion.
"""
from hashlib import sha256
import re
from urllib.parse import quote

from review_disposable_profile_backup import (
    TIMESTAMP, exact_children, exact_document, verify_generation,
)
from review_disposable_vector_census import API, PREFIX, UID, page_all

HEX = re.compile(r"[a-f0-9]{64}")
BOARD = re.compile(r"b(?:0[1-9]|10)")
DESIGN = re.compile(r"[A-Za-z0-9_-]{1,128}_(?:[1-9]|10)")
BOARD_FIELDS = ["ownerUid", "assetId", "status", "updatedAt"]
LEAF_TYPES = ("stars", "reactions", "reports", "comments")
EXISTENCE_MASK = ["__pointify_census_no_content__"]
# Limit read cost before inspecting four exact own leaves under each root.
MAX_ROOTS = 20


def list_snapshot(request, collection, read_time, fields, bound):
    return page_all(lambda token: request(
        "GET", f"{API}/{collection}", params={
            "readTime": read_time,
            "showMissing": "true",
            "mask.fieldPaths": fields,
            "pageSize": min(bound, 20),
            **({"pageToken": token} if token else {}),
        },
    ), "documents", bound=bound)


def path_parts(rows, collection):
    prefix = f"{PREFIX}/{collection}/"
    found = {}
    for row in rows:
        name = row.get("name", "")
        key = name.removeprefix(prefix)
        if not name.startswith(prefix) or not key or "/" in key or key in found:
            raise ValueError(f"Invalid or duplicate {collection} path")
        found[key] = row
    return found


def board_observation(request, uid, read_time):
    rows = request("POST", API + ":runQuery", payload={
        "readTime": read_time,
        "structuredQuery": {
            "from": [{"collectionId": "expertPresetBoard"}],
            "where": {"fieldFilter": {
                "field": {"fieldPath": "ownerUid"}, "op": "EQUAL", "value": {"stringValue": uid},
            }},
            "select": {"fields": [{"fieldPath": field} for field in BOARD_FIELDS]},
            "limit": 11,
        },
    })
    if not isinstance(rows, list) or not rows or any(
        row.get("readTime") != read_time or row.get("skippedResults", 0) != 0 for row in rows
    ):
        raise ValueError("Curated ownership query did not prove the snapshot")
    owned = path_parts([r["document"] for r in rows if "document" in r], "expertPresetBoard")
    if any(not BOARD.fullmatch(slot) for slot in owned):
        raise ValueError("Noncanonical curated slot belongs to owner")
    for i in range(1, 11):
        slot = f"b{i:02}"
        path = f"expertPresetBoard/{slot}"
        exact, _ = exact_document(request, path, BOARD_FIELDS, read_time)
        fields = exact["fields"] if exact is not None else {}
        matches = fields.get("ownerUid") == {"stringValue": uid}
        if matches != (slot in owned) or (matches and exact != owned[slot]):
            raise ValueError("Curated keyspace and owner index disagree")
        if matches:
            if (
                set(fields) != set(BOARD_FIELDS)
                or not HEX.fullmatch(fields.get("assetId", {}).get("stringValue", ""))
                or fields.get("status", {}).get("stringValue") not in {"published", "hidden"}
                or not TIMESTAMP.fullmatch(fields.get("updatedAt", {}).get("timestampValue", ""))
            ):
                raise ValueError("Curated owner record does not match supported schema")
            exact_children(request, path, read_time, set())
    return {slot: doc["updateTime"] for slot, doc in owned.items()}


def owner_leaves(request, uid, read_time):
    roots = path_parts(
        list_snapshot(request, "designs", read_time, EXISTENCE_MASK, MAX_ROOTS),
        "designs",
    )
    social = {}
    for key in roots:
        for leaf in LEAF_TYPES:
            path = f"designs/{quote(key, safe='')}/{leaf}/{quote(uid)}"
            record, _ = exact_document(request, path, EXISTENCE_MASK, read_time)
            # Read collection IDs even when the exact leaf does not exist: a missing
            # intermediary may still have orphaned descendant documents.
            exact_children(request, path, read_time, set())
            if record is not None:
                if not DESIGN.fullmatch(key):
                    raise ValueError("Owner social record under noncanonical design root")
                social[f"designs/{key}/{leaf}/{uid}"] = record["updateTime"]
    owner_path = f"profiles/{quote(uid)}"
    child_colls = exact_children(request, owner_path, read_time, {"blocks"})
    if child_colls:
        blocks = path_parts(
            list_snapshot(request, owner_path + "/blocks", read_time, EXISTENCE_MASK, 9),
            owner_path + "/blocks",
        )
        if not blocks:
            raise ValueError("Advertised block collection is not visible at snapshot")
        for key, row in blocks.items():
            if not UID.fullmatch(key) or not TIMESTAMP.fullmatch(row.get("updateTime", "")):
                raise ValueError("Unrecognized block or missing intermediary")
            path = f"{owner_path}/blocks/{key}"
            exact, _ = exact_document(request, path, EXISTENCE_MASK, read_time)
            if exact != row:
                raise ValueError("Block query disagrees with exact leaf")
            exact_children(request, path, read_time, set())
            social[path] = row["updateTime"]
    if len(social) > 8:
        raise ValueError("Authored-social evidence exceeds canonical deletion bound")
    return social


def owner_recipe_slots(request, uid, read_time):
    root = "expertRecipeRequests/" + quote(uid)
    root_doc, _ = exact_document(request, root, EXISTENCE_MASK, read_time)
    if root_doc is not None:
        raise ValueError("Unexpected materialized recipe request parent")
    collection = exact_children(request, root, read_time, {"slots"})
    fields = ["ownerUid", "createdAt"]
    found = path_parts(
        list_snapshot(request, root + "/slots", read_time, fields, 11), root + "/slots",
    ) if collection else {}
    if collection and not found:
        raise ValueError("Advertised recipe slot directory is not visible")
    valid = {str(i) for i in range(1, 11)}
    if not set(found) <= valid:
        raise ValueError("Unknown owner recipe slot")
    for slot in sorted(valid):
        path = f"{root}/slots/{slot}"
        doc, _ = exact_document(request, path, fields, read_time)
        if doc != found.get(slot):
            raise ValueError("Recipe slot snapshot disagrees with exact document")
        if doc is not None and (
            doc["fields"].get("ownerUid") != {"stringValue": uid}
            or not TIMESTAMP.fullmatch(doc["fields"].get("createdAt", {}).get("timestampValue", ""))
        ):
            raise ValueError("Unrecognized recipe slot owner or timestamp")
        exact_children(request, path, read_time, set())
    return {slot: doc["updateTime"] for slot, doc in found.items()}


def inspect_curated_social(request, uid, created_ms, read_time=None):
    if not UID.fullmatch(uid) or type(created_ms) is not int or created_ms <= 0:
        raise ValueError("Require exact disposable UID and generation")
    verify_generation(request, uid, created_ms)
    entitlement_path = "expertPresetEntitlements/" + quote(uid)
    ent, observed = exact_document(request, entitlement_path, ["enabled", "slot"], read_time)
    if ent is not None:
        f = ent["fields"]
        if (
            set(f) != {"enabled", "slot"}
            or type(f.get("enabled", {}).get("booleanValue")) is not bool
            or not BOARD.fullmatch(f.get("slot", {}).get("stringValue", ""))
        ):
            raise ValueError("Unexpected exact curated entitlement")
    exact_children(request, entitlement_path, observed, set())
    boards = board_observation(request, uid, observed)
    leaves = owner_leaves(request, uid, observed)
    recipes = owner_recipe_slots(request, uid, observed)
    verify_generation(request, uid, created_ms)
    return {
        "state": "read_only_curated_social_observation_not_a_fence",
        "uid": uid, "createdAtMs": created_ms, "readTime": observed,
        "operation": sha256(f"pointify-preview-erasure:{uid}".encode("ascii")).hexdigest(),
        "boardSlots": boards, "socialPaths": leaves, "recipeSlots": recipes,
        "entitlementUpdateTime": ent["updateTime"] if ent else None,
        "unverified": [
            "unknown historical social namespaces and identities",
            "server-admin and client writers fenced",
            "public aliases and cache/readback",
        ],
    }
