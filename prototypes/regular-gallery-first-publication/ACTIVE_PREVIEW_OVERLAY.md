# Regular first-publication overlay: exact active Preview Rules

Source-only procedure for issues #474 and #608, not a deployment. The
reviewed post-Expert-Images baseline (129,728 bytes) is also pinned. Its
composed Regular review SHA-256 is
`f64ec61fbc7061a587efcb748a3e26aafaea011ce507209955eec68e6d946983`.
The overlay is still optional and does not force adopted receipts onto legacy
clients or activate the client flag. Never upload either active Rules export.

 The starred Dec 19 18:51
Pointify Community Preview Rules UTF-8 export is pinned by SHA-256 in the composer
(126,312 bytes, including the last newline). Never commit that export. If the
fingerprint differs, stop and review the actual starred revision independently.

From this directory, with the exact local export:

```
python3 -m unittest test_compose_active_preview.py
python3 compose_active_preview.py /private/path/active.rules /private/path/composite.rules
POINTIFY_EMULATOR_COMPOSITE=/private/path/composite.rules \
  firebase emulators:exec --project demo-pointify-regular-rules --only firestore 'node fixture.mjs'
```

The fixture accepts only a loopback emulator and exact demo project; it
reconstructs and fingerprints the baseline from the supplied composite. The cases
use synthetic data only. They include incomplete batches, owner/wrong account,
generation, immutability, hidden/erasure guards, legacy writes, and draft and
published hide/restore. Existing Rules, including every owner-hide, backup,
guest, and account-erasure clause, remain byte-for-byte intact. This does not
create an image page writer or grant read/list access to private receipts.
