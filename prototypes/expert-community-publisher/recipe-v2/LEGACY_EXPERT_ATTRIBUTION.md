# Legacy Expert V2 attribution inventory (local demo only)

Use this as a read-only evidence check before considering historical media
migration for account Hide. It does not backfill owner keys, alter a
configuration flag, mount a route, or connect to real Firebase. A classification
is an audit result, not a publication or a claim about deployed data.

## Trusted join, no inference

1. Page the full `expertV2PublicMedia` collection by canonical document-ID
   cursor (maximum 10 rows; one lookahead), not the bounded public recent feed.
   Project only status, optional owner key and stored MIME/digest/hotspots.
2. Reverse query `expertV2TrustedJobs` by exact `publicationId` (limit 2).
   A valid unique published job must have the canonical
   `sha256(uid)-jobId` ID and `sha256(jobDocumentId)` must reproduce the
   media document's ID. The recorded owner, status, renderer/generation and
   digest fields must agree. Ambiguity stops the row even if one match looks
   better. An existing public owner key is not independent proof.
3. Check the exact same-key `expertV2PrivateReviews` metadata. Hash its
   trusted-record owner and compare, and verify the stored reviewed digest,
   MIME and hotspots match the public record. No media bytes are requested.
4. From that trusted private owner only, read the ten exact numeric-recipe
   mailbox slots. Require the original receipt, whose
   `sha256(slot + ":" + createdAt)` matches the trusted job's ID, validate its
   exact numeric recipe schema, then check the canonical recipe digest and
   output MIME. A replaced slot is not a fallback receipt.

Source seams: `read_recipe_slot.py` (receipt/job ID), `firestore_claim.py`
(canonical recipe digest), `pointify_recipe_worker.py` (server review metadata),
and `publication_gateway.py` (atomic trusted job/public association). Each
page uses a read-only Firestore transaction. Results expose at most hashed
owner keys for fully verified rows, never raw UIDs, recipes, jobs or media.
The metadata checks are **not** an independent hash of stored render bytes.

## Unresolved rows

Missing job, erased review or reused/missing receipt cannot be proven by
the current schema alone. No owner is returned; do not infer from the recent
feed, pixel similarity, title, raw UID string, or an old public owner field.
The exact missing evidence is the original server-bound
owner/job/publication association and same-key render receipt plus original
mailbox receipt or independently retained immutable canonical recipe record.
There is no repository proof of a live historical archive containing those
records. Keep unmatched media quarantined or excluded under attribution
enforcement after its separately approved migration; do not quietly guess
or generate new user data. No current UI/backend activation is authorized.

## Disposable replay

Start Firestore emulator 1.19.8 using
`--host 127.0.0.1 --port 8946 --project_id demo-pointify-attribution --single_project_mode true`.
From this directory run
`FIRESTORE_EMULATOR_HOST=127.0.0.1:8946 PYTHONPATH=.. python -m unittest -v test_legacy_expert_attribution_emulator`.
Only the generated synthetic fixtures use writes. The inventory asserts
read-only transactions and never uses write or unprojected payload calls.
