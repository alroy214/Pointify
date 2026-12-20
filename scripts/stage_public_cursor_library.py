"""Private complete-library staging; no network writer or public route."""
from dataclasses import dataclass
from hashlib import sha256
import json
import re
from time import monotonic
from types import MappingProxyType

from firebase_gallery_catalog import Unavailable
from firebase_library_exact_top import MAX_FILE_BYTES, review_exact_public_library

ASSET = re.compile(r"cursor-[a-f0-9]{64}\.(?:png|pointify)")
DIGEST = re.compile(r"[a-f0-9]{64}")
MAX_MANIFEST_BYTES = 350_000


@dataclass(frozen=True, repr=False)
class StagedCursorLibrary:
    manifest: bytes
    _sources: tuple
    _assets: MappingProxyType

    def asset(self, name, *, sha256_digest):
        """Read one bounded binary by its staged name and exact expected digest."""
        if (type(name) is not str or ASSET.fullmatch(name) is None
                or type(sha256_digest) is not str or DIGEST.fullmatch(sha256_digest) is None):
            raise Unavailable()
        payload = self._assets.get(name)
        if payload is None or sha256(payload).hexdigest() != sha256_digest:
            raise Unavailable()
        return payload

    def render(self, *, render_library, confirmed_release_digests, previous_stems):
        """Invoke the existing renderer only after separate trusted release proof.

        The future publisher provides its reviewed renderer. This private
        module does not bring GitHub-side staging dependencies into Render.
        """
        if type(confirmed_release_digests) is not dict or not callable(render_library):
            raise Unavailable()
        for entry in json.loads(self.manifest)["assets"]:
            if confirmed_release_digests.get(entry["file"]) != entry["sha256"]:
                raise Unavailable()
        return render_library(
            regular=self._sources[0], expert=self._sources[1],
            public_assets=confirmed_release_digests, previous_stems=previous_stems,
        )


def stage_cursor_library(db, *, cutoff, enabled=False, clock=monotonic):
    """Use the already-authorized complete snapshot reader, without adding authority.

    The manifest is metadata-only. Binary assets are consumed one at a time,
    and the publisher must later obtain independent release-side digests.
    """
    regular, expert, payloads = review_exact_public_library(db, cutoff=cutoff, enabled=enabled, clock=clock)
    assets = {}
    for source in (regular, expert):
        for entry in source["rows"]:
            stem = entry["row"]["stem"]
            for suffix, key in (("png", "pngDigest"), ("pointify", "profileDigest")):
                name, digest = f"{stem}.{suffix}", entry[key]
                payload = payloads.get(name)
                if (name in assets or ASSET.fullmatch(name) is None
                        or type(payload) is not bytes or not 1 <= len(payload) <= MAX_FILE_BYTES
                        or sha256(payload).hexdigest() != digest):
                    raise Unavailable()
                assets[name] = {"file": name, "bytes": len(payload), "sha256": digest}
    if assets.keys() != payloads.keys():
        raise Unavailable()
    manifest = json.dumps({
        "schema": 1, "revision": regular["revision"],
        "assets": [assets[name] for name in sorted(assets)],
    }, separators=(",", ":"), sort_keys=True).encode("ascii")
    if len(manifest) > MAX_MANIFEST_BYTES:
        raise Unavailable()
    return StagedCursorLibrary(manifest, (regular, expert), MappingProxyType(payloads))
