"""Shared exact-receipt binding for the trusted Preview provider wire."""
from hashlib import sha256
import json

MAX_TRUSTED_REQUEST = 384


def receipt_digest(receipt):
    if (type(receipt) is not tuple or len(receipt) != 2
            or any(type(part) is not str or not part for part in receipt)):
        raise ValueError("missing trusted Firestore receipt")
    return sha256(json.dumps(receipt, separators=(",", ":")).encode("utf-8")).hexdigest()
