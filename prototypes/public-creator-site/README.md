# Preview creator App Links · review-only static source

Refs #334. This folder is a proposed isolated static artifact for the existing
`pointify-expert-preview.vercel.app` domain. It must never be deployed as part
of the authenticated worker bundle. No Firebase data, new hosting, deployment
or published link is included. Do not repoint the Vercel domain or release an
APK on the basis of fixture results.

App and browser use a narrow split Preview contract: exact read of
`publicCreatorProfiles/{alias}`, followed by one or two exact opaque child
reads. The current public name and IDs come from the index; the index contains
no cursor titles. A title is rendered only while its own exact read succeeds.
If no child can be read, no profile is rendered. No UID, credential, list,
redirect, worker or arbitrary URL is used. Expert items are not in this pilot.

See [the rollout checklist](../../community/firebase-preview/PUBLIC_CREATOR_CARD_ROLLOUT.md)
for the default-off Rules, trusted writer, and limitations. The real Preview
configuration, approval and signed link remain separate from this source draft.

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
