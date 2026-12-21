"""Operator-only staging for one explicitly approved synthetic Preview Vector creator.

No scheduler, service identity, data export, auth/signing setting, or public enablement.
"""
import argparse
from hashlib import sha256
import json
import os
from pathlib import Path
import re
from secrets import token_hex
import sys

ROOT = Path(__file__).resolve().parents[1]
sys.path[:0] = [str(ROOT), str(Path(__file__).resolve().parent)]
from firestore_server import Document, Firestore, STAMP, Timestamp, decode_fields, native_erasure_operation_path

PROJECT = "pointify-community-preview"
SCOPE = "approved-synthetic-public-vector-creator"
OPERATOR = "POINTIFY_PREVIEW_CREATOR_OPERATOR"
OPAQUE = re.compile(r"[a-f0-9]{32}")
HEX64 = re.compile(r"[a-f0-9]{64}")
UID = re.compile(r"[A-Za-z0-9_-]{1,128}")
SLOT = re.compile(r"1[0]|[1-9]")
HANDLE = re.compile(
    r"(cosmic|lunar|swift|amber|mint|nova|quiet|solar|pixel|misty|coral|cloud|glow|silver|frost|velvet)_"
    r"(otter|fox|owl|panda|gecko|moth|comet|mouse|finch|robot|quokka|koala|rabbit|whale|lynx|frog)_[0-9]{4}"
)
FIELDS = {"schema", "scope", "uid", "generation", "slot", "handle", "publishedAt",
          "alias", "item", "rulesSha256"}


def match(pattern, value):
    return type(value) is str and pattern.fullmatch(value) is not None


def reviewed_permit(value):
    if (type(value) is not dict or set(value) != FIELDS or type(value["schema"]) is not int
            or value["schema"] != 1 or value["scope"] != SCOPE
            or not match(UID, value["uid"]) or type(value["generation"]) is not int
            or not 1 <= value["generation"] <= (1 << 63) - 1 or not match(SLOT, value["slot"])
            or not match(HANDLE, value["handle"]) or not match(STAMP, value["publishedAt"])
            or not match(OPAQUE, value["alias"]) or not match(OPAQUE, value["item"])
            or value["alias"] == value["item"] or not match(HEX64, value["rulesSha256"])):
        raise ValueError("Explicit one-fixture Preview approval is invalid")
    return value


def exact_snapshot(db, tx, paths):
    names = {db.path(path): path for path in paths}
    rows = db.request("POST", ":batchGet", {"documents": list(names), "transaction": tx})
    if type(rows) is not list:
        raise ValueError("Incomplete Firestore snapshot")
    result = {}
    for row in rows:
        if type(row) is not dict or ("found" in row) == ("missing" in row):
            raise ValueError("Malformed Firestore snapshot")
        doc = row.get("found")
        if "found" in row and (type(doc) is not dict or type(doc.get("updateTime")) is not str
                               or type(doc.get("fields")) is not dict):
            raise ValueError("Malformed Firestore document")
        name = row["missing"] if "missing" in row else doc.get("name")
        if type(name) is not str or name not in names or names[name] in result:
            raise ValueError("Unexpected or duplicate Firestore snapshot row")
        result[names[name]] = None if doc is None else Document(doc["updateTime"], decode_fields(doc["fields"]))
    if len(result) != len(names):
        raise ValueError("Incomplete Firestore snapshot")
    return result


def required(rows, path):
    doc = rows[path]
    if doc is None:
        raise ValueError("Authoritative Preview fixture is missing")
    return doc.fields


def marker_present(rows, path):
    doc = rows[path]
    if doc is None:
        return False
    if doc.fields.get("state") != "visible":
        raise ValueError("Creator account is not visible")
    return True


def authorized_projection(db, raw_permit, *, stage=False):
    permit = reviewed_permit(raw_permit)
    if db.prefix != f"projects/{PROJECT}/databases/(default)/documents":
        raise ValueError("Wrong Firestore project")
    owner, slot, alias, item = (permit[k] for k in ("uid", "slot", "alias", "item"))
    config = ("config", "community")
    generation = ("communityAccountErasureAccountGenerations", owner)
    profile = ("profiles", owner)
    vector = ("designs", owner + "_" + slot)
    legacy_marker = ("communityVectorAccountVisibility", owner)
    owner_marker = ("communityVectorOwnerVisibility", owner)
    operation = native_erasure_operation_path(owner)[1]
    blocked = [(name, key) for name in ("communityAccountErasureOperations", "communityAccountErasureOwnerFences")
               for key in (operation, operation.upper())]
    index_path = ("publicCreatorProfiles", alias)
    private_path = ("publicCreatorIndexBindings", alias)
    destinations = [index_path, (*index_path, "items", item), private_path, (*private_path, "items", item)]
    paths = [config, generation, profile, vector, legacy_marker, owner_marker, *blocked, *destinations]

    def reconcile(tx):
        rows = exact_snapshot(db, tx, paths)
        policy = required(rows, config)
        if (policy.get("enabled") is not True or policy.get("publicReadEnabled") is not True
                or policy.get("publicCreatorSplitEnabled", False) is not False):
            raise ValueError("Stage only behind the disabled Preview creator gate")
        saved_generation = required(rows, generation).get("createdAtMs")
        if (type(saved_generation) is not int or saved_generation != permit["generation"]
                or any(rows[path] is not None for path in blocked)):
            raise ValueError("Creator generation changed or an erasure fence is present")
        marker_bits = {"vectorMarker": marker_present(rows, legacy_marker),
                       "ownerMarker": marker_present(rows, owner_marker)}
        handle = permit["handle"]
        shown = required(rows, profile)
        if shown.get("handle") != handle or shown.get("displayName") != handle:
            raise ValueError("Current public creator label is not the approved fixture label")
        label = "Pointer " + slot
        stamp = Timestamp(permit["publishedAt"])
        source = required(rows, vector)
        if (source.get("ownerUid") != owner or source.get("slot") != slot or source.get("title") != label
                or source.get("status") != "published" or type(source.get("version")) is not int
                or source["version"] != 1 or source.get("hasImage") is not False
                or source.get("publishedAt") != stamp):
            raise ValueError("Current published Vector is not the reviewed fixture")
        binding = {"schema": 1, "uid": owner, "generation": saved_generation, **marker_bits}
        planned = [
            {"alias": alias, "name": "@" + handle, "items": [item]},
            {"id": item, "title": label},
            {**binding, "items": [item]},
            {**binding, "slot": slot, "publishedAt": stamp},
        ]
        observed = [rows[path] for path in destinations]
        if any(doc is not None for doc in observed):
            if not all(doc is not None and doc.fields == want for doc, want in zip(observed, planned)):
                raise ValueError("Alias collision or incomplete previous staging; no overwrite")
            return "already-staged", []
        if not stage:
            return "ready-to-stage-four", []
        return "staged-four", [db.write(path, docs, exists=False)
                               for path, docs in zip(destinations, planned)]

    return db.transact(reconcile, read_only=not stage)


def exact_rules_digest(local_rules, expected):
    content = local_rules.read_bytes()
    if (len(content) > 512_000 or sha256(content).hexdigest() != expected
            or any(part not in content for part in (b"publicCreatorSplitEnabled",
                    b"match /publicCreatorProfiles/{alias}", b"match /publicCreatorIndexBindings/{alias}"))):
        raise ValueError("Exact reviewed deployed Preview split rules not attested")


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--new-ids", action="store_true", help="Generate two opaque IDs locally; no ADC")
    ap.add_argument("--permit", type=Path, help="Private reviewed one-fixture approval JSON; never commit it")
    ap.add_argument("--active-rules", type=Path, help="Exact already deployed Preview Rules export; never deploy here")
    ap.add_argument("--stage", action="store_true", help="Create exactly four documents while public gate is off")
    args = ap.parse_args()
    if args.new_ids:
        if args.stage or args.permit or args.active_rules:
            ap.error("Local ID generation cannot be combined with Preview access")
        first, second = token_hex(16), token_hex(16)
        while first == second:
            second = token_hex(16)
        print(json.dumps({"alias": first, "item": second}))
        return
    if (not args.permit or not args.active_rules or os.environ.get(OPERATOR) != PROJECT
            or os.environ.get("FIRESTORE_EMULATOR_HOST")):
        ap.error("Exact Preview operator opt-in, reviewed fixture and active rules are required")
    try:
        with args.permit.open("rb") as source:
            raw = source.read(4097)
        if len(raw) > 4096:
            raise ValueError("Malformed operator permit")
        permit = reviewed_permit(json.loads(raw))
        exact_rules_digest(args.active_rules, permit["rulesSha256"])
        from hosting.preview_mount import adc_supplier

        db = Firestore(PROJECT, oauth_token=adc_supplier(), quota_project=PROJECT)
        print(authorized_projection(db, permit, stage=args.stage))
    except Exception:
        # Avoid exception args, service bodies, native UIDs, and auth details in logs.
        print("Preview creator operation stopped without a verified success", file=sys.stderr)
        raise SystemExit(1) from None


if __name__ == "__main__":
    main()
