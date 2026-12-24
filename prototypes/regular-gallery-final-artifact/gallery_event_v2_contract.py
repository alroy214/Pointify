"""Private, unmounted v2 per-marker delivery contract (proposal only).

No authentication, storage, network, sender, or publishing code here. Callers MUST
be a future separately reviewed server adapter reading an authoritative transaction;
never construct these observations from event input, a client, or archive fields.
#732 Regular v1 stays unchanged. Expert publication_gateway currently copies only
reviewed PNG/hotspot/mime into public media; its delivery schema1 has no committed
source fence or logical revision. Expert therefore has NO existing adapter.
A future adapter needs genuine original recipe/public-safe representation bound to
owner generation, job, reviewed digest, current version and explicit public-recipe
consent; never copy private prompts or invent recipes from a raster. Retire authority
must be independently proved by the existing committed identity, even when media
was removed. This helper is disabled by default and cannot enable any delivery.
"""
from dataclasses import dataclass
from hashlib import sha256
import json
import re


_HEX = re.compile(r"[0-9a-f]{64}")
_MAX_REVISION = (1 << 53) - 1
_MAX_ASSET = 8 * 1024 * 1024


def _require(condition):
    if not condition:
        raise ValueError("invalid-gallery-event-proof")


def _digest(value):
    return type(value) is str and _HEX.fullmatch(value) is not None


def _json_digest(value):
    return sha256(json.dumps(value, sort_keys=True, separators=(",", ":"),
                             ensure_ascii=True).encode("ascii")).hexdigest()


@dataclass(frozen=True, repr=False)
class ObservedCommittedMarker:
    """Private trusted-adapter input; flags are obligations, not authentication."""
    kind: str
    wake: str
    logical_revision: int
    source_fence: str
    visibility: str
    current_authority_verified: bool
    content_authority_verified: bool = False
    expert_original_recipe_verified: bool = False
    explicit_public_recipe_consent: bool = False
    png: bytes = b""
    recipe_or_profile: bytes = b""
    png_sha256: str | None = None
    recipe_or_profile_sha256: str | None = None
    public_metadata_sha256: str | None = None


@dataclass(frozen=True, repr=False)
class EventEnvelope:
    kind: str
    wake: str
    revision: int
    fence: str
    visibility: str
    commitment: str | None

    def wire(self):
        """Opaque canonical envelope; no image, recipe, prompt, IDs or raw metadata."""
        _require(self.kind in ("regular", "expert"))
        _require(_digest(self.wake) and _digest(self.fence))
        _require(type(self.revision) is int and 1 <= self.revision <= _MAX_REVISION)
        _require(self.visibility in ("current", "retired"))
        _require(_digest(self.commitment) if self.visibility == "current"
                 else self.commitment is None)
        return {"schema": 2, "kind": self.kind, "wake": self.wake,
                "revision": self.revision, "fence": self.fence,
                "visibility": self.visibility, "commitment": self.commitment}


def _asset_bytes(payload, expected):
    _require(type(payload) is bytes and 0 < len(payload) <= _MAX_ASSET)
    _require(_digest(expected) and sha256(payload).hexdigest() == expected)


def prepare_envelope(observed, *, enabled=False):
    _require(enabled is True and type(observed) is ObservedCommittedMarker)
    _require(observed.current_authority_verified is True)
    commitment = None
    if observed.visibility == "current":
        _require(observed.content_authority_verified is True)
        if observed.kind == "expert":
            _require(observed.expert_original_recipe_verified is True
                     and observed.explicit_public_recipe_consent is True)
        _asset_bytes(observed.png, observed.png_sha256)
        _asset_bytes(observed.recipe_or_profile, observed.recipe_or_profile_sha256)
        _require(_digest(observed.public_metadata_sha256))
        commitment = _json_digest({"domain": "pointify-gallery-content-v2",
                                   "kind": observed.kind,
                                   "png": observed.png_sha256,
                                   "recipeOrProfile": observed.recipe_or_profile_sha256,
                                   "publicMetadata": observed.public_metadata_sha256})
    else:
        # Retire carries no cached content or source-private bytes. New revisions
        # originate in the committed durable record, not a dispatch ACK timestamp.
        _require(observed.visibility == "retired" and observed.png == b""
                 and observed.recipe_or_profile == b"" and observed.png_sha256 is None
                 and observed.recipe_or_profile_sha256 is None
                 and observed.public_metadata_sha256 is None)
    result = EventEnvelope(observed.kind, observed.wake, observed.logical_revision,
                           observed.source_fence, observed.visibility, commitment)
    result.wire()
    return result


def classify_against_current(candidate, authoritative, prior=None):
    """Pure proposal: no I/O. Authoritative is fresh independently authenticated.

    A writer must also reobserve the same revision/fence immediately before
    promotion, verify immutable exact asset bytes, CAS its single-identity ledger,
    and independently read back actual promoted bytes prior to delivery success.
    Compare only the exact stable cursor; no whole-library fallback.
    """
    _require(type(candidate) is EventEnvelope and type(authoritative) is EventEnvelope)
    candidate.wire()
    authoritative.wire()
    if (candidate.kind, candidate.wake) != (authoritative.kind, authoritative.wake):
        return "conflict"
    if candidate != authoritative:
        return "stale" if candidate.revision < authoritative.revision else "conflict"
    if prior is None:
        return "apply"
    _require(type(prior) is EventEnvelope)
    prior.wire()
    if (prior.kind, prior.wake) != (candidate.kind, candidate.wake):
        return "conflict"
    if prior == candidate:
        return "duplicate"
    if prior.revision >= candidate.revision:
        return "conflict"
    return "apply"


if __name__ == "__main__":
    # Offline synthetic fixture only. None of these bytes are real user data.
    import unittest
    from dataclasses import replace

    class ContractTest(unittest.TestCase):
        def setUp(self):
            png, recipe = b"fixture-png", b"fixture-profile"
            self.row = ObservedCommittedMarker(
                "regular", "a" * 64, 1, "b" * 64, "current", True, True,
                png=png, recipe_or_profile=recipe,
                png_sha256=sha256(png).hexdigest(),
                recipe_or_profile_sha256=sha256(recipe).hexdigest(),
                public_metadata_sha256="c" * 64)

        def make(self, **changes):
            return prepare_envelope(replace(self.row, **changes), enabled=True)

        def test_disabled(self):
            with self.assertRaises(ValueError):
                prepare_envelope(self.row)

        def test_canonical_and_private(self):
            first = self.make()
            self.assertEqual(first, self.make())
            self.assertEqual(set(first.wire()), {"schema", "kind", "wake", "revision",
                                                "fence", "visibility", "commitment"})
            self.assertNotIn("fixture-", str(first.wire()))
            self.assertEqual(first.wire()["schema"], 2)

        def test_unverified_or_invalid(self):
            for changes in ({"current_authority_verified": False},
                            {"content_authority_verified": False},
                            {"png": b"wrong"}, {"recipe_or_profile": b"wrong"},
                            {"recipe_or_profile": b""}, {"wake": "bad"},
                            {"kind": "other"}, {"source_fence": "bad"},
                            {"logical_revision": True}, {"logical_revision": 0},
                            {"logical_revision": _MAX_REVISION + 1},
                            {"public_metadata_sha256": None}):
                with self.subTest(changes=changes), self.assertRaises(ValueError):
                    self.make(**changes)

        def test_expert_needs_both_proofs(self):
            for authentic, consent in ((False, False), (True, False), (False, True)):
                with self.assertRaises(ValueError):
                    self.make(kind="expert", expert_original_recipe_verified=authentic,
                              explicit_public_recipe_consent=consent)
            expert = self.make(kind="expert", expert_original_recipe_verified=True,
                               explicit_public_recipe_consent=True)
            self.assertNotEqual(expert.commitment, self.make().commitment)

        def test_retire_supersedes(self):
            current = self.make()
            with self.assertRaises(ValueError):
                self.make(visibility="retired")
            retired = self.make(visibility="retired", logical_revision=2,
                                source_fence="d" * 64, png=b"", recipe_or_profile=b"",
                                png_sha256=None, recipe_or_profile_sha256=None,
                                public_metadata_sha256=None)
            self.assertIsNone(retired.commitment)
            self.assertEqual(classify_against_current(current, retired, current), "stale")
            self.assertEqual(classify_against_current(retired, retired, current), "apply")
            self.assertEqual(classify_against_current(retired, retired, retired), "duplicate")

        def test_update_exact_identity_and_fence(self):
            previous = self.make()
            updated = self.make(logical_revision=2, source_fence="e" * 64,
                                public_metadata_sha256="f" * 64)
            self.assertEqual(classify_against_current(updated, updated, previous), "apply")
            self.assertEqual(classify_against_current(previous, previous, updated), "conflict")
            self.assertEqual(classify_against_current(previous, previous, previous), "duplicate")
            self.assertEqual(classify_against_current(updated, previous), "conflict")
            self.assertEqual(classify_against_current(updated, replace(updated, fence="1" * 64)), "conflict")
            self.assertEqual(classify_against_current(updated, updated, replace(previous, wake="2" * 64)), "conflict")
            self.assertEqual(classify_against_current(previous, replace(previous, wake="2" * 64)), "conflict")

    unittest.main()
