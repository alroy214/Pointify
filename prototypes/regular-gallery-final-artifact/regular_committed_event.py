"""Default-off, private exact committed Regular event preparation; no dispatch or writes."""
from dataclasses import dataclass
from hashlib import sha256
import json

from firebase_gallery_vector import Unavailable
from regular_firestore_contract import (
    PREFIX, _delivery_path, _delivery_row, _hex, _observe_regular_stable,
)


def _commitment(value):
    return sha256(json.dumps(value, sort_keys=True, separators=(",", ":")).encode("ascii")).hexdigest()


@dataclass(frozen=True, repr=False)
class CommittedRegularEvent:
    stable_id: str
    source_version: str
    delivery_revision: int
    content_revision: str
    source_fence: str

    def content_envelope(self):
        """Planner contract only; sending still requires a reviewed authenticated transport.

        The existing wake is private and must never be written to a page or log.
        Keep sourceVersion and delivery revision in the server-only fence. The
        opaque content revision matches the create-only planner, not updateTime.
        """
        return {"schema": 1, "kind": "regular", "wake": self.stable_id, "revision": self.content_revision}


def prepare_committed_regular_event(db, stable_id, *, enabled=False):
    """Read one exact existing delivery and full trusted current asset pair atomically.

    Future caller: trusted post-commit delivery seam, using its verified stable
    selector only. Never call this with client-provided event/receipt metadata.
    Actual caller and workflow send are intentionally not wired in this draft.
    """
    if enabled is not True or getattr(db, "prefix", None) != PREFIX or not _hex(stable_id):
        raise Unavailable()

    def read(tx):
        observed, assets, source_version = _observe_regular_stable(
            db, tx, stable_id, with_assets=True, with_descriptor=True,
        )
        (row,) = db.read(tx, _delivery_path(stable_id), require_complete=True)
        delivery = _delivery_row(row, stable_id)
        if (delivery is None or delivery["visibility"] != "current"
                or delivery["sourceVersion"] != source_version
                or observed.get("stableId") != stable_id or observed.get("visibility") != "current"):
            raise Unavailable()
        png_digest, profile_digest = observed.get("pngSha256"), observed.get("profileSha256")
        if (set(assets) != {"png", "profile", "descriptor"}
                or not _hex(png_digest) or not _hex(profile_digest)):
            raise Unavailable()
        for key, digest in (("png", png_digest), ("profile", profile_digest)):
            blob = assets[key]
            if type(blob) is not bytes or not blob or sha256(blob).hexdigest() != digest:
                raise Unavailable()
        descriptor = assets["descriptor"]
        public_stem = "cursor-" + sha256(("pointify-regular-descriptor-stem-v1\n" + stable_id).encode("ascii")).hexdigest()
        if (type(descriptor) is not dict or set(descriptor) != {"kind", "stem", "caption", "publishedAt"}
                or descriptor["kind"] != "vector" or descriptor["stem"] != public_stem
                or descriptor["caption"] != "Vector"):
            raise Unavailable()
        content_revision = _commitment({"descriptor": descriptor, "pngSha256": png_digest,
                                        "profileSha256": profile_digest})
        # Same logical delivery pending -> accepted is idempotent. Source revision
        # or content change produces a different server-only fence; never echo it
        # as a raw owner/source identifier to an unreviewed client or workflow.
        fence = _commitment({"schema": 1, "kind": "regular-committed-event", "stableId": stable_id,
                             "sourceVersion": source_version, "deliveryRevision": delivery["revision"],
                             "contentRevision": content_revision})
        result = CommittedRegularEvent(stable_id, source_version, delivery["revision"], content_revision, fence)
        return result, []

    return db.transact(read, read_only=True)
