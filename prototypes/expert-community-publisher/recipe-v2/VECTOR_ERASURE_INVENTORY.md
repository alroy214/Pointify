# Vector/profile and authored reaction ownership inventory

Source-only demo evidence for one part of #61 erasure. No deletion, live rules,
Auth calls, IAM, credentials, deployment, legacy CLI or current #95 changes.

- The root page point-reads `profiles/{uid}` and its exact canonical design
  slots, reverse-queries `handles` by exact uid (limit 2), and
  `designs` by exact ownerUid (limit 11 for ten slots). A handle is counted
  only if the canonical generated profile points to that one uid-only claim.
  A design root is counted only at `designs/{uid}_{slot}` with matching owner,
  listed status and slot in 1–10. Conflicting ownership, noncanonical paths,
  orphan handles and mixed schemas yield incomplete results. Design metadata
  reads do not pull render/pointer payload.
- #92 Firestore rules and the #95 Android reaction repository derive actor
  from `designs/{designId}/reactions/{actorUid}`; legacy reaction fields
  contain an allowlisted emoji and timestamp but no queryable author field.
  The collection-group scan reads **document names only** (at most 12 plus
  one lookahead per page). Then the slice checks the exact matching actor's
  row shape and parent design metadata, without fetching other actors'
  reaction content. A neighboring design is never returned as owned merely
  because this account authored a reaction to it.
- Unknown/mixed path forms, invalid reaction fields and orphan parents remain
  incomplete. For the reactions segment, callers must inspect every cursor page
  and accumulate all incomplete reasons; an empty page or a single clear
  prefix does not certify absence. If an unsupported cursor/path aborts,
  the entire scope remains incomplete. This is not proof of full account
  erasure, and does not cover stars/counters, blocks/reports/comments,
  descendants of owned designs, Expert, backups or Auth.
- Demo transactions are read-only. An approved real erasure adapter would
  first establish active verified lease and same-owner writer fences, then
  use exact-owner transactions per category, and must independently verify
  absence. This source does not provide any live transport or deletion code.

Run Firestore emulator 1.19.8 with
`--host 127.0.0.1 --port 8948 --project_id demo-pointify-vector-erase --single_project_mode true`.
From this directory:
`FIRESTORE_EMULATOR_HOST=127.0.0.1:8948 PYTHONPATH=.. python -m unittest -v test_vector_erasure_inventory_emulator`.
The fixture resets only its synthetic local project and the inventory itself
asserts it has no mutating request paths.
