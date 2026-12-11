# Recipe-only Expert publication: prototype
This track is not deployed and is not wired to the existing V1 worker. It
does not make new V1 raster generation available on Preview. It captures the
revised product direction: save the V2 recipe at initial generation, recreate
those same pixels for public viewing; viewers need only the ready media.

- The existing typed vector profile path stays intact. Expert publication only
  offers a saved immutable recipe created by Pointify. No imported profile,
  file bytes, arbitrary prompt text, URL, shell command, model path, or image
  decoder ever crosses the recipe boundary.
- The staging schema contains exactly two client metadata fields (owner and
  server-created timestamp) and the versioned numeric recipe. This pins
  model ID, a zero-padded 12-token array against the exact model vocabulary,
  uint32 seed, output kind and motion, and hotspot cell. Model ID 1 refers to
  the pinned Pointify m-p1 artifact. Version 2 includes the integer-only
  noise expansion demonstrated in this folder. Value-based routing selects
  only built-in format/motion, never a resource location.
- The trusted renderer independently repeats validation and resolves IDs from
  its pinned files, imposes account and global rate and concurrency caps,
  fixed output dimensions and runtime, and writes exact validated output.
  That worker is the only writer of public PNG/GIF; the Firestore admin path
  must enforce the same limits itself because Admin SDK calls bypass rules.
  The app reviews the actual rendition before the only publish action.
  Optional content classification would be independent of these controls.
- The preferred no-new-host pilot to investigate is a bounded, trusted
  repository worker with a narrowly scoped Preview identity. The current
  draft service is a proof, not an activated hosted endpoint. Existing
  curated assets and vector posts remain. Keep queue gated off until owned
  worker, least-privilege identity, expiry cleanup/quotas, exact phone/worker
  RGBA + GIF frame/hotspot parity and guest readback are demonstrated.
- The rules insertion was tested locally atop the prior reviewed Preview
  baseline SHA-256
  `5d2134ed22793f9601a87d322955cd5ec89326fdf2279dca778f9ae13fca0fde`.
  Re-read the live rules before considering a deployment; do not deploy
  a historical full-file replacement. Only an authenticated verified pilot
  owner can create a queue record in their own bounded slot. Updates, deletes
  and direct public raster writes remain denied to clients. Test the full
  combined Preview policy including existing legacy reads/reporting.

## Seed parity check
```sh
javac -d classes RecipeNoise.java RecipeNoiseParity.java
python verify-recipe-noise.py
```
68 seeds, including minimum/maximum and signed/unsigned boundaries, produce
69,632 identical float32 samples between the Java and Python functions.
This proves the seed expansion only, not identical rendered pixels across
ARM64 Android and Linux. No Android or release behavior is changed here.

## Pilot quotas and failover
Account verification is Firebase email verification, not merely creation of an
account. Target limits are 25 unique AI publication requests per verified
account per UTC day, 250 actual new renders per UTC day across primary and
backup together, and 100 simultaneous public profiles per account. Local
generation, guest viewing and a retry of the same HTTP request do not count.
An actual fallback render still spends global capacity. Hiding a published
profile frees an active place, but does not restore today's allowance. Fill
the active counter from the canonical catalog and reconcile existing vector
profiles before enabling it; these helpers do not change the existing slots.

`publication_limits.py` and `render_lease.py` are tested state transitions.
The trusted dispatcher must store the new lease token and quota reservation
together in a Firestore transaction before starting the expensive render.
Finalize using the same generation token and the current owner/receipt in
a transaction; never update public data from a stale worker. The two
providers must run exactly the same manifest and emit matching pixels,
animation timing and hotspot. The current prototype does not grant either
provider Firebase permissions or expose any public upload route.
