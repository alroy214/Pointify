# Fire-tip v1 and future server parity (design only)

The local flame clip is **not a V2 asset or submission**. The Android app can
stage only the original numeric V2 recipe/pulse or still after the existing
Community handoff; the local flame preview has no staging action. No application
or server fallback may send local PNG/GIF bytes, an opaque vector, URL, Base64,
free text, or wildcard motion under a V2 recipe.

If a shared version is requested, pin a separate protocol/version and motion ID
(e.g. `fire_tip_v1`). Permit only the already verified model and exactly one
reviewed `fire`/`flame` vocabulary token plus zero padding, bounded seed and
hotspot, an explicit GIF type, and no unknown inputs. A valid recipe can still
decline on unsafe output geometry; decline creates no public listing or pulse.
Treat the exact motion timing/encoder as part of this new version: the raw
kernel proof uses 590 ms, and the Android pointer-safe playback uses 1,180 ms
with the same phase ratios. Neither value changes existing V2 media.

Both trusted Preview providers reconstruct the same original raster locally,
derive a six-frame fixed-geometry timeline and preserve the supplied hotspot.
Before considering publication, compare hashes across actual ARM64 and provider
renders at the **original raster** boundary (including model/vocab/palette/noise),
then exact RGBA-frame order, frame delays, hotspot and dimensions. The existing
x86-64 C ABI parity demonstrates the motion kernel only; provider or ARM64
inference may still diverge. Require exact encoder byte identity only if the
same canonical encoder is implemented. Otherwise require strict decoded parity
and tie review/approval to the actual **server-created** GIF digest, never a
client file or hash. Preserve one approval tied to exact recipe, motion version,
protocol, provider response/receipt, MIME and immutable public media digest.

Tests should use only deterministic synthetic/pinned-model fixtures and
isolated providers: exact allowlist and malformed/unknown rejection, derived
artifacts and failover determinism, no old V2 mutation or request upgrade,
disabled/unavailable endpoint defaults, identity/quota stages, tampered proof
and publication without approval rejected. No server rollout, wildcard subject
motion, retroactive changes to old published bytes, or new release path is
included here.

