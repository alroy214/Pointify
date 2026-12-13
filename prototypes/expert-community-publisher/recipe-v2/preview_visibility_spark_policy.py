"""Explicit optional Spark ticket admission and one bounded trusted cleanup pass."""
from dataclasses import dataclass
import re
from time import time

from firestore_server import STAMP, encode
from preview_native_visibility_function import LIVE_RECEIPTS, _QUOTA, _right_transport

_HASH = re.compile(r"[a-f0-9]{64}")
_REVISION = re.compile(r"0|[1-9][0-9]{0,18}")
_RECEIPT_FIELDS = {"owner", "session", "action", "revision", "expiresAt"}
_QUOTA_FIELDS = {"windowSeconds", "window", "count"}
_MAX_BATCH = 50  # Reviewable hard per-call ceiling, not a deployed production cap.


def _valid_int(value, low, high):
    return type(value) is int and low <= value <= high


@dataclass(frozen=True, slots=True)
class SparkProofLimits:
    window_seconds: int
    per_owner_mints: int
    global_mints: int
    cleanup_batch: int
    cleanup_grace_seconds: int

    def valid(self):
        return (_valid_int(self.window_seconds, 1, 86400)
                and _valid_int(self.per_owner_mints, 1, 2**31-1)
                and _valid_int(self.global_mints, self.per_owner_mints, 2**31-1)
                and _valid_int(self.cleanup_batch, 1, _MAX_BATCH)
                and _valid_int(self.cleanup_grace_seconds, 1, 86400))


class SparkVisibilityProofPolicy:
    def __init__(self, db=None, *, enabled=False, demo=False, limits=None):
        self._db, self._demo = db, demo
        self._limits = limits if (enabled is True and type(limits) is SparkProofLimits and limits.valid()
                                  and _right_transport(db, demo)) else None

    def _ready(self, db):
        if self._limits is None or db is not self._db or not _right_transport(db, self._demo):
            raise PermissionError("proof policy unavailable")
        return self._limits

    def admit(self, db, tx, kind, owner_hash, now):
        limits = self._ready(db)
        if (kind not in ("nonce", "ticket") or type(owner_hash) is not str or not _HASH.fullmatch(owner_hash)
                or not _valid_int(now, 1, 2**63-1)):
            raise PermissionError("proof policy unavailable")
        window = now // limits.window_seconds
        paths = ((_QUOTA, owner_hash), (_QUOTA, "global"))
        rows = db.read(tx, *paths)
        writes = []
        for path, row, cap in zip(paths, rows, (limits.per_owner_mints, limits.global_mints), strict=True):
            used = 0
            if row is not None:
                prior = row.fields
                if (prior.keys() != _QUOTA_FIELDS or not _valid_int(prior["windowSeconds"], 1, 86400)
                        or prior["windowSeconds"] != limits.window_seconds or not _valid_int(prior["window"], 0, window)
                        or not _valid_int(prior["count"], 1, 2**31-1) or not STAMP.fullmatch(row.version)):
                    raise PermissionError("proof quota unavailable")
                if prior["window"] == window:
                    used = prior["count"]
            if used >= cap:
                raise PermissionError("proof quota unavailable")
            writes.append(db.write(path, {"windowSeconds":limits.window_seconds, "window":window, "count":used+1},
                                   exists=False if row is None else None, version=None if row is None else row.version))
        return writes

    def cleanup_expired(self, *, clock=time):
        """One trusted maintenance pass only. No timer, requests, or synthetic collection cleanup."""
        db = self._db
        limits = self._ready(db)
        now = int(clock())
        if not _valid_int(now, limits.cleanup_grace_seconds+1, 2**63-1):
            raise PermissionError("proof cleanup unavailable")
        cutoff = now - limits.cleanup_grace_seconds
        query = {
            "from":[{"collectionId":LIVE_RECEIPTS}],
            "where":{"fieldFilter":{"field":{"fieldPath":"expiresAt"},"op":"LESS_THAN",
                                    "value":encode(cutoff)}},
            "orderBy":[{"field":{"fieldPath":"expiresAt"},"direction":"ASCENDING"}],
            "limit":limits.cleanup_batch,
        }
        prefix = db.path((LIVE_RECEIPTS,)) + "/"

        def plan(tx):
            rows = db.request("POST", ":runQuery", {"structuredQuery":query,"transaction":tx})
            docs = [row["document"] for row in rows if "document" in row]
            if len(docs) > limits.cleanup_batch:
                raise PermissionError("proof cleanup unavailable")
            paths, seen = [], set()
            for doc in docs:
                name, version = doc.get("name"), doc.get("updateTime")
                if (type(name) is not str or not name.startswith(prefix) or name in seen
                        or not _HASH.fullmatch(name[len(prefix):]) or type(version) is not str
                        or not STAMP.fullmatch(version)):
                    raise PermissionError("proof cleanup unavailable")
                seen.add(name)
                paths.append((LIVE_RECEIPTS, name[len(prefix):]))
            writes = []
            for path, listed, row in zip(paths, docs, db.read(tx, *paths), strict=True):
                # Same read-write txn plus exact update time precondition. If the
                # receipt vanished or changed, do not delete a replacement.
                if row is None or row.version != listed["updateTime"]:
                    continue
                if not _expired_receipt(row.fields, cutoff):
                    raise PermissionError("proof cleanup schema unavailable")
                writes.append({"delete":db.path(path), "currentDocument":{"updateTime":row.version}})
            return len(writes), writes

        return db.transact(plan)


def _expired_receipt(fields, cutoff):
    if (fields.keys() != _RECEIPT_FIELDS or not _valid_int(fields["expiresAt"], 1, cutoff-1)
            or any(type(fields[k]) is not str or not _HASH.fullmatch(fields[k]) for k in ("owner","session"))):
        return False
    action, rev = fields["action"], fields["revision"]
    return ((action == "review" and rev == "") or (action in ("hide", "restore")
            and type(rev) is str and _REVISION.fullmatch(rev) and int(rev) < 2**63-1))
