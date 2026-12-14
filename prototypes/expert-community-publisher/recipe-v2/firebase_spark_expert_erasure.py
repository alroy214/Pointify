"""Spark V2 Expert publication cleanup, not an account-erasure terminal.

The caller supplies an owner-bound reviewed manifest and a Firestore transport
using that owner's freshly reauthenticated Firebase ID token (never Admin).
The deployed rules, not this manifest, authorize the actual document writes.
No Auth identity, publications outside these exact IDs, or other data are touched.
"""
from dataclasses import dataclass
import re

_ID = re.compile(r"[A-Za-z0-9_-]{1,128}")
_SHA256 = re.compile(r"[0-9a-f]{64}")
_STAMP = re.compile(r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\.[0-9]{1,9})?Z")
_MAX_PAGE = 20
_ROOT = "projects/pointify-community-preview/databases/(default)/documents"

@dataclass(frozen=True)
class ExpertPublication:
    publication_id: str
    owner_uid: str
    media_sha256: str
    media_update_time: str
    in_recent_feed: bool

def exact_cleanup_writes(entry: ExpertPublication, authenticated_uid: str) -> dict:
    """Return Firestore Commit writes for a single exact, reviewed candidate.

    Feed membership must come from a trusted review. If the review is stale,
    Firestore rejects the entire operation; never retry by guessing membership.
    The hash is part of the review record; live Rules independently compare the
    authoritative proof's hash and media hash.
    """
    if (
        not isinstance(authenticated_uid, str)
        or _ID.fullmatch(authenticated_uid) is None
        or entry.owner_uid != authenticated_uid
        or not isinstance(entry.publication_id, str)
        or _SHA256.fullmatch(entry.publication_id) is None
        or not isinstance(entry.media_sha256, str)
        or _SHA256.fullmatch(entry.media_sha256) is None
        or not isinstance(entry.media_update_time, str)
        or _STAMP.fullmatch(entry.media_update_time) is None
        or type(entry.in_recent_feed) is not bool
    ):
        raise ValueError("reviewed Expert scope is invalid")
    on_existing_doc = {"exists": True}
    writes = [{
        "delete": f"{_ROOT}/expertV2PublicMedia/{entry.publication_id}",
        "currentDocument": {"updateTime": entry.media_update_time},
    }]
    if entry.in_recent_feed:
        writes.insert(0, {
            "transform": {
                "document": f"{_ROOT}/expertV2PublicFeed/recent",
                "fieldTransforms": [{
                    "fieldPath": "ids",
                    "removeAllFromArray": {
                        "values": [{"stringValue": entry.publication_id}],
                    },
                }],
            },
            "currentDocument": on_existing_doc,
        })
    return {"writes": writes}

class ReviewRequired(RuntimeError):
    """No further writes are safe until an independent read reconciles state."""

def erase_expert_publications(entries, *, authenticated_uid, commit, checkpoint):
    """Attempt exact reviewed Spark commits one at a time, with durable resume.

    `commit` must use the request-bound Firebase user credentials, online
    Firestore Commit (not a queued local mutation), and return the decoded commit response.
    `checkpoint(entry, state)` must durably compare-and-set None -> pending
    and pending -> acknowledged, returning the prior state. Scope the checkpoint
    to UID, publication ID, update time and reviewed hash. No acknowledgement means
    stop; a separate observer must reconcile a lost response before resumption.
    This returns only acknowledged writes, not independent public absence.
    """
    from itertools import islice
    entries = tuple(islice(entries, _MAX_PAGE + 1))
    if len(entries) > _MAX_PAGE:
        raise ValueError("too many publications in this manifest page")
    ids = {entry.publication_id for entry in entries}
    if len(ids) != len(entries):
        raise ValueError("manifest contains duplicate publication IDs")
    batches = [exact_cleanup_writes(entry, authenticated_uid) for entry in entries]
    acknowledged = []
    for entry, body in zip(entries, batches):
        previous = checkpoint(entry, "pending")
        if previous == "acknowledged":
            acknowledged.append(entry.publication_id)
            continue
        if previous is not None:
            raise ReviewRequired("prior write is unresolved; independently reconcile")
        try:
            response = commit(body)
            if (
                not isinstance(response, dict)
                or not isinstance(response.get("writeResults"), list)
                or len(response["writeResults"]) != len(body["writes"])
                or not isinstance(response.get("commitTime"), str)
                or _STAMP.fullmatch(response["commitTime"]) is None
            ):
                raise ValueError("invalid Firestore Commit acknowledgement")
        except Exception:
            raise ReviewRequired("write not acknowledged; independently reconcile") from None
        if checkpoint(entry, "acknowledged") != "pending":
            raise ReviewRequired("checkpoint changed; independently reconcile")
        acknowledged.append(entry.publication_id)
    return tuple(acknowledged)
