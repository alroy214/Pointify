# Expert V2 erasure coverage precheck

Read-only demonstrator built on #166. It is not a route, deletion adapter, a
checkpoint or a production inventory. The caller must supply a trusted UID;
only the dedicated loopback Firestore emulator/project is accepted.

One read-only transaction checks trusted jobs, private review ownership and
relationships, the complete small public-media snapshot via the existing
trusted reverse joins, and the subject's active count and recent-feed entries.
Projection masks exclude media bytes. Results never return a UID or neighboring
IDs. Any unresolved legacy public owner could be the subject; even a plausible
public owner key is insufficient. Missing job-review/media references, malformed
or unreconciled schema and truncated snapshots yield no candidate IDs. Each
top-level evidence query is bounded to 25 results plus one lookahead; a larger
catalog explicitly returns partial rather than silently evaluating its first
page. The Feed is not an inventory and absence from it does not rule out media.

This is a snapshot, not deletion permission or proof of a live deployment.
Before a cleanup adapter could use such evidence, the erasure coordinator
must fence all relevant writers, implement resumable verified large-catalog
coverage, resolve historical attribution and re-check under a current lease.
This slice does not cover mailbox slot cleanup, user quotas, V1 or curated
paths, Auth, backup, vector, shared counters, or retention decisions.

Run Firestore emulator 1.19.8 against `demo-pointify-attribution`.
From recipe-v2 run
`FIRESTORE_EMULATOR_HOST=127.0.0.1:8947 PYTHONPATH=.. python -m unittest -v test_expert_erasure_inventory_emulator test_legacy_expert_attribution_emulator`.
The test module clears only that isolated demo project's fake fixture data.
