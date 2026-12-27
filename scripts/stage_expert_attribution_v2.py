"""Unmounted private owner writer v2 envelope. Existing v1 stage unchanged."""
from dataclasses import dataclass
from hashlib import sha256
import json

from firebase_gallery_catalog import Unavailable
from firebase_library_exact_top import review_exact_public_library, MAX_LIBRARY_BYTES
from firebase_library_expert_attribution_producer import proof_commitment
from stage_public_cursor_library import _stage_v1_payload, MAX_MANIFEST_BYTES, StagedCursorLibrary

MAGIC = b"POINTIFY-LIBRARY/1\n"


def _canonical(value):
    return json.dumps(value, ensure_ascii=True, sort_keys=True, separators=(",", ":")).encode("ascii")


def _need(ok):
    if not ok:
        raise Unavailable()


@dataclass(frozen=True, repr=False)
class _StagedExpertAttributionV2:
    # Not accepted by the existing v1 route; future owner-only writer binding
    # explicitly chooses this private type and re-reads for manifest freshness.
    base: StagedCursorLibrary
    proof: tuple

    def encoded(self):
        _need(type(self.base) is StagedCursorLibrary and type(self.proof) is tuple)
        v1 = json.loads(self.base.manifest)
        _need(v1.keys() == {"schema", "revision", "assets"} and v1["schema"] == 1)
        catalog = self.base.catalog(revision=v1["revision"])
        proof = list(self.proof)
        commitment = proof_commitment(catalog["expert"], proof)
        manifest = _canonical({**v1, "schema": 2, "expertProofCommitment": commitment})
        metadata = _canonical({"schema": 2, "revision": v1["revision"], **catalog, "expertProof": proof})
        _need(0 < len(manifest) <= MAX_MANIFEST_BYTES and 0 < len(metadata) <= MAX_MANIFEST_BYTES)
        return manifest, metadata

    def manifest_bytes(self):
        return self.encoded()[0]

    def bundle(self):
        manifest, metadata = self.encoded()
        parts = [MAGIC, len(manifest).to_bytes(4, "big"), manifest,
                 len(metadata).to_bytes(4, "big"), metadata]
        total = 0
        for claim in json.loads(manifest)["assets"]:
            raw = self.base.asset(claim["file"], sha256_digest=claim["sha256"])
            _need(type(raw) is bytes and len(raw) == claim["bytes"]
                  and sha256(raw).hexdigest() == claim["sha256"])
            total += len(raw)
            _need(total <= MAX_LIBRARY_BYTES)
            parts.append(raw)
        return sum(map(len, parts)), parts


def stage_expert_attribution_v2(db, *, cutoff, enabled=False, clock, note=lambda *_: None,
                                read_legacy_assets=None, guest_read=None, expert_guest_read=None,
                                read_legacy_asset_batch=None, discovery_factory=None):
    """Unwired; only a trusted exact owner OIDC binding may ever call this.

    The authoritative factory must opt into the private catalog continuation;
    ordinary v1 and event writers remain byte-for-byte untouched. No caller
    selector, request data, grant, upload or public publication here.
    """
    _need(enabled is True and callable(discovery_factory))
    regular, expert, payloads, proof = review_exact_public_library(
        db, cutoff=cutoff, enabled=True, clock=clock, note=note, read_legacy_assets=read_legacy_assets,
        guest_read=guest_read, expert_guest_read=expert_guest_read, read_legacy_asset_batch=read_legacy_asset_batch,
        discovery_factory=discovery_factory, expert_attribution_v2=True,
    )
    staged = _StagedExpertAttributionV2(_stage_v1_payload(regular, expert, payloads, note), tuple(proof))
    staged.encoded()  # Require complete proof before returning any v2 bytes.
    return staged
