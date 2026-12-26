"""Pure same-publication Expert replacement plan; not registered with any route.

The transaction adapter must load exact records, enforce current admin policy,
account generation/erasure/visibility, then commit the masked plan with document
versions. A trusted worker, never an owner request, constructs the private stage.
No create/publish gateway call, credential, network, or public write lives here.
"""
from dataclasses import dataclass
from datetime import datetime, timezone
from hashlib import sha256
import json
import re

from firestore_server import Timestamp
from publication_gateway import Conflict, UID, ID, _owner_id, _recent_review, _wire_image
from validate_recipe import validate_recipe


IMAGE_FIELDS = ("payload", "sha256", "mime", "hotspotX", "hotspotY")


def _id(value):
    return type(value) is str and re.fullmatch(ID, value) is not None


def _revision(value):
    return type(value) is int and 0 <= value < 2**31


def _origin_matches(value, generation):
    if type(value) is not Timestamp:
        return False
    origin = datetime.fromisoformat(value.value.replace("Z", "+00:00"))
    if origin.tzinfo is None:
        return False
    delta = origin - datetime(1970, 1, 1, tzinfo=timezone.utc)
    return (delta.days * 86400000 + delta.seconds * 1000 + delta.microseconds // 1000) >= generation


@dataclass(frozen=True, repr=False)
class UpdateBinding:
    slot: int
    slot_created_at: str
    job: str
    publication: str
    owner_generation: int
    prior_revision: int
    prior_sha256: str
    request_id: str
    recipe_sha256: str

    def validate(self, uid):
        if (type(uid) is not str or UID.fullmatch(uid) is None or
                type(self.slot) is not int or self.slot not in range(1, 11) or
                type(self.slot_created_at) is not str or
                re.fullmatch(r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\.[0-9]{1,9})?Z", self.slot_created_at) is None or
                not all(_id(v) for v in (self.job, self.publication, self.prior_sha256,
                                          self.request_id, self.recipe_sha256)) or
                type(self.owner_generation) is not int or self.owner_generation <= 0 or
                not _revision(self.prior_revision) or self.prior_revision == 2**31 - 1):
            raise Conflict()
        if sha256(f"{self.slot}:{self.slot_created_at}".encode()).hexdigest() != self.job:
            raise Conflict()
        owner, ident = _owner_id(uid, self.job)
        if sha256(ident.encode()).hexdigest() != self.publication:
            raise Conflict()
        return owner, ident

    def receipt_key(self, uid):
        _, ident = self.validate(uid)
        return sha256(("pointify-expert-update-v1\n" + ident + "\n" + self.request_id).encode()).hexdigest()

    def commitment(self, uid):
        _, ident = self.validate(uid)
        return sha256(json.dumps([ident, self.slot, self.slot_created_at, self.publication, self.owner_generation,
                                  self.prior_revision, self.prior_sha256, self.request_id,
                                  self.recipe_sha256], separators=(",", ":")).encode()).hexdigest()


def recipe_digest(recipe):
    validate_recipe(recipe)
    return sha256(json.dumps(recipe, sort_keys=True, separators=(",", ":")).encode()).hexdigest()


@dataclass(frozen=True, repr=False)
class UpdatePlan:
    trusted_patch: dict
    private_patch: dict
    public_patch: dict
    receipt: dict
    visibility: str


def plan_same_record(uid, binding, *, current_generation, trusted, current_review,
                     public, stage, receipt, now):
    """Inputs are exact same-transaction, complete authoritative snapshots.

    Stage is a proposed admin-only revision review record: binding commitment,
    canonical recipe, existing private review image fields and review timestamp.
    The old private review origin stays fixed to the original publication; the
    receipt must be created atomically with the three masked existing-row patches.
    None means an exact committed retry, not permission to perform a write.
    """
    owner, _ = binding.validate(uid)
    if (type(current_generation) is not int or current_generation != binding.owner_generation or
            not isinstance(trusted, dict) or not isinstance(current_review, dict) or
            not isinstance(public, dict) or trusted.get("owner") != owner or
            trusted.get("publicationId") != binding.publication or
            trusted.get("status") != "published" or
            trusted.get("publicationWithdrawn", False) is not False or
            current_review.get("ownerUid") != uid or
            not _origin_matches(current_review.get("createdAt"), current_generation) or
            public.get("ownerKey") != owner or public.get("status") != "published"):
        raise Conflict()
    visibility = public.get("publicationVisibility", "visible")
    revision = trusted.get("publicationRevision", 0)
    current = _wire_image(public)["sha256"]
    if (visibility not in ("visible", "hidden") or not _revision(revision) or
            trusted.get("reviewSha256") != current or
            _wire_image(current_review)["sha256"] != current):
        raise Conflict()
    commitment = binding.commitment(uid)
    if receipt is not None:
        if (receipt != {"commitment": commitment, "revision": binding.prior_revision + 1,
                        "sha256": current} or revision != binding.prior_revision + 1):
            raise Conflict()
        return None
    if (revision != binding.prior_revision or current != binding.prior_sha256 or
            not isinstance(stage, dict) or set(stage) != {"commitment", "recipe", "review"} or
            stage["commitment"] != commitment or recipe_digest(stage["recipe"]) != binding.recipe_sha256):
        raise Conflict()
    review = stage["review"]
    if not isinstance(review, dict) or set(review) != set(IMAGE_FIELDS) | {"ownerUid", "createdAt"} or review["ownerUid"] != uid:
        raise Conflict()
    _recent_review(review, now)
    if not _origin_matches(review["createdAt"], current_generation):
        raise Conflict()
    new = _wire_image(review)["sha256"]
    images = {k: review[k] for k in IMAGE_FIELDS}
    next_revision = revision + 1
    return UpdatePlan(
        trusted_patch={"reviewSha256": new, "publicationRevision": next_revision,
                       "publicationRecipeSha256": binding.recipe_sha256},
        private_patch=dict(images), public_patch=dict(images),
        receipt={"commitment": commitment, "revision": next_revision, "sha256": new},
        visibility=visibility,
    )
