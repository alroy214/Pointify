# Preview creator App Links · review-only static source

Refs #334. This folder is a proposed isolated static artifact for the existing
`pointify-expert-preview.vercel.app` domain. It must never be deployed as part
of the authenticated worker bundle. No Firebase data, new hosting, deployment
or published link is included. Do not repoint the Vercel domain or release an
APK on the basis of fixture results.

The app and the fallback browser page read a single, exact, anonymous Firestore
Preview document at `publicCreatorCards/{alias}`. A link uses one explicit,
opaque lowercase 32-hex alias. No raw account ID, credentials, query, redirect,
resolver server, or renderer is needed. The only fields allowed in a response
are `alias` (matching ID), `name`, and `designs` (1–24 public labels).
Both readers reject malformed/foreign records and never render HTML from data.

**Not a live collection contract yet.** The existing vector creator catalog
uses account IDs and verified display-name reads; the Expert feed does not
provide the alias mapping. A separately reviewed, trusted projection must
bind an explicit alias to a single public creator and use current enabled,
visible and non-erased state for both creator and featured rows at read time.
A browser-exposed document must contain only the three safe fields. Any private
binding, generation or evidence belongs outside it. Require exact guest get
only; deny list and all client writes. Evaluate existing account hiding, per
cursor visibility, erasure, stale projection, and revocation in Emulator before
deploying the Preview rules. An hourly cached file alone cannot authorize a
live profile. Do not create a public alias by guessing a UID or hashing one
client-side. The app does not expose the legacy creator path as a fallback.

No certificate is seeded. After an authorized compatible Preview has passed
signing verification, use SDK `apksigner` and `apkanalyzer` on that exact
trusted APK to generate a separate output directory:

```
python3 prepare_static.py /path/to/approved-signed-preview.apk /path/to/fresh-output \
  --approved-fingerprint "$VERIFIED_PREVIEW_CERT_FINGERPRINT" \
  --approved-apk-sha256 "$VERIFIED_COMBINED_PREVIEW_APK_SHA256"
node --test profile.test.mjs
```

Verify the exact APK against the sanctioned signing evidence first; this script
checks the package, signature, required approved fingerprint and exact approved
combined APK digest. A separately signed child-PR artifact is not the target,
even if it has the same certificate and application ID. The output has only static files; the worker source, deployment
protection and credentials remain untouched. Verify HTTP 200 JSON with no
redirect at the same HTTPS host’s `/.well-known/assetlinks.json`. Then verify
anonymous browser and actual signed installed App Link against an approved
visible test creator, then hidden/missing, before publishing any gallery link.
