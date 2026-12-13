# Operator attribution inventory: disposable Firestore only

Reuses #166 trusted publication ↔ job ↔ private review ↔ original numeric
slot lineage and the exact collection/owner-key contract of #204. No record
is inferred from name, pixels, latest feed, or asserted ownerKey alone.
Record payloads are never read. Output is aggregate JSON only.

The catalog is scanned ascending by canonical public document ID, in one
read-only transaction, at most eight pages of ten plus one lookahead per
page. No cursor is supplied externally. If a next row remains at the limit,
a key is invalid, the cursor cannot advance, or a provider/read is incomplete,
return no totals and exit nonzero. The recent feed is not used as a catalog.
More than 80 rows means no complete audit from this demo; do not silently
reuse the first pages to enable anything.

Mutually exclusive totals:
- matched: existing ownerKey independently matches original trusted ancestry;
- unattributed: ownerKey absent but ancestry establishes the trusted owner;
- mismatched: available proof conflicts or uses invalid owner/provider fields;
- unknown: incomplete/ambiguous ancestry or unrecognized public shape.

The numeric missing-owner-key field independently counts all absent owner
keys, including unresolved rows. Proven provider/generation buckets count
both verified matched and recoverable unattributed rows. Accepted triples
are the exact #166 trust lanes, primary/1 or backup/1 or backup/2; invalid
role/generation is mismatch even if other metadata appears consistent.
These counts do not establish that an old worker deployment is absent or
that any live provider document has been read.

## Preconditions for an eventual provider comparison (not executed)

Pin every relevant serving origin and immutable exact gateway/build revision
(the #204 draft is not deployed); both catalog/direct reader and trusted
publisher must use the same owner attribution/visibility contract. Pin the
same Firestore Preview project/database/schema and relevant feature flags,
same renderer/model provenance and configured role, and the same immutable
catalog snapshot, or intentionally controlled disposable replay. Compare
provider/generation buckets only for identical fully reconciled publication
ancestry under those pins; separate live snapshots can differ legitimately,
and equal aggregates alone never prove record-by-record parity. No live
credentials, provider probes, real catalog access, gate enablement or backfill
are part of this demo.

Use local Firestore emulator 1.19.8 with `--host 127.0.0.1 --port 8972
--project_id demo-pointify-attribution --single_project_mode true`.
`FIRESTORE_EMULATOR_HOST=127.0.0.1:8972 PYTHONPATH=.. python -m expert_attribution_operator_audit`.
Tests: `python -m unittest -v test_expert_attribution_operator_audit_emulator test_legacy_expert_attribution_emulator`.
