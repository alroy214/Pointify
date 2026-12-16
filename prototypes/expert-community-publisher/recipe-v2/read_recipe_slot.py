"""Worker-side read of the bounded V2 Firestore mailbox, before claiming a render."""
from datetime import datetime
from hashlib import sha256
import re

from firestore_claim import claim_render
from validate_recipe import validate_recipe


def _decode(value):
    if type(value) is not dict or len(value) != 1:
        raise ValueError("invalid Firestore field")
    if "integerValue" in value:
        raw = value["integerValue"]
        if type(raw) is not str or re.fullmatch(r"-?[0-9]{1,19}", raw) is None:
            raise ValueError("invalid Firestore integer")
        return int(raw)
    if "arrayValue" in value:
        items = value["arrayValue"].get("values", [])
        if type(items) is not list or len(items) != 12:
            raise ValueError("invalid Firestore token array")
        return [_decode(item) for item in items]
    raise ValueError("non-numeric value is not an Expert recipe")


def read_owned_recipe_slot(db, uid, slot, now):
    # Firebase UID is a trusted identity claim; never interpret it as a path.
    if type(uid) is not str or re.fullmatch(r"[A-Za-z0-9_-]{1,128}", uid) is None:
        raise ValueError("invalid owner")
    if type(slot) is not int or slot not in range(1, 11):
        raise ValueError("invalid queue slot")
    if now.utcoffset() is None:
        raise ValueError("authoritative worker clock needed")
    path = db.path(f"expertRecipeRequests/{uid}/slots/{slot}")
    rows = db.request("batchGet", {"documents": [path]})
    if len(rows) != 1 or "found" not in rows[0]:
        raise LookupError("recipe not found")
    document = rows[0]["found"]
    fields = document["fields"]
    if document["name"] != path or fields.keys() != {"ownerUid", "createdAt", "recipe"}:
        raise ValueError("invalid queue record")
    if fields["ownerUid"] != {"stringValue": uid}:
        raise PermissionError("recipe owner mismatch")
    timestamp = fields["createdAt"]["timestampValue"]
    created = datetime.fromisoformat(timestamp.replace("Z", "+00:00"))
    if created.utcoffset() is None or created > now:
        raise ValueError("invalid queue receipt timestamp")
    recipe = {key: _decode(value) for key, value in fields["recipe"]["mapValue"]["fields"].items()}
    validate_recipe(recipe)
    # The slot can be reused; bind retries to the original trusted creation time.
    job_id = sha256(f"{slot}:{timestamp}".encode()).hexdigest()
    return job_id, recipe, (path, document["updateTime"])


def claim_owned_recipe_slot(db, *, uid, slot, now, verified_email, primary_available,
                            backup_ready, expected_receipt=None):
    if verified_email is not True:
        raise PermissionError("verified email required")
    job_id, recipe, receipt = read_owned_recipe_slot(db, uid, slot, now)
    if expected_receipt is not None and receipt != expected_receipt:
        raise ValueError("recipe slot changed before dispatch")
    outcome = claim_render(db, uid=uid, job_id=job_id, raw_recipe=recipe, now=now,
                           verified_email=verified_email, primary_available=primary_available,
                           backup_ready=backup_ready, receipt=receipt)
    return job_id, recipe, outcome
