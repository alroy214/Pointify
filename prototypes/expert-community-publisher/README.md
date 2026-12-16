# Expert Community: canonical Preview publisher prototype

The user stipulates that the Community can contain only cursor profiles
created in Pointify, from its ordinary editor or its own AI. Imported PNG/GIF
and externally generated media are not eligible. The ordinary vector path is
unchanged. This is **source validation**, not an image-content filter.

This offline prototype uses the same pinned Pointify m-p1 weights, palette and
native kernel as the installed Expert mode. The service creates a new,
deterministic rendition from numeric recipe IDs plus a seed. Its private
review shows the exact rendition and publication rechecks the exact digest,
owner, draft revision and receipt. It does not accept a file, external URL,
client-generated pixels, arbitrary caption text or a client provenance claim.
The four known subjects are a proof vocabulary, not the full product list.

The HTTP and Firestore adapter are not provisioned or wired into Android by
this patch. No Firebase rules deployment, service configuration, quota or
billing change is included. Do not use this prototype to enable a public
write path. Before real Preview: provide a trusted Preview-only worker and
Firebase identity, review the rules against the live baseline, wire the
Android review receipt and explicit publish flow, demonstrate live exact-byte
readback and rollback, and verify the worker model license/terms and quotas.
The existing curated Expert tab remains untouched.

## Run on the Firestore emulator only

Use the requirements file and an existing loopback Firestore emulator
configured for the demo project `demo-pointify-expert-durable`. Fetch the
same pinned model, palette and vocabulary used by the APK using the
instructions in [the Expert pack note](../expert-repro/DOWNLOADABLE-SPRITE.md).
Do not put weights or credentials in the repository. Build the host library
from the repository kernel, not from a request-provided path:

```sh
cc -O3 -ffp-contract=off -shared -fPIC app/src/spritePack/c/pointify-mp1.c -lm -o /tmp/pointify-mp1.so
cd prototypes/expert-community-publisher
FIRESTORE_EMULATOR_HOST=127.0.0.1:18855 \
POINTIFY_SPRITE_ASSETS=/path/to/pinned/assets \
POINTIFY_SPRITE_NATIVE=/tmp/pointify-mp1.so \
python -m unittest -v test_durable_publisher test_pointify_sprite_renderer
```

The tests verify actual generated PNG and GIF publication into a local
Firestore transaction, exact readback, refusal of files in the wire payload,
and rejection of a digest that does not match what the user reviewed. An
emulator pass does not verify Firebase Auth, account entitlements, public
catalog access, or publication from a real tablet.
