# Expert V2 claim and finalize: erasure fence proof

Source-only, based on #173. `claim_render` now reads the owner marker with
the existing quota/job/recipe receipt transaction, before deciding whether
to queue, charge, reuse or claim a job. The worker's `_finish` reads the
same marker together with its actual job lease, receipt and private review
before the write. The owner key comes from the same trusted owner UID as
the job namespace. No endpoint or public publisher is changed.

Missing is permitted only for an exact explicit Firestore missing row.
A well-formed visible or hidden state (optional nonnegative integral
revision) allows the previous private workflow; erasing, unknown/invalid
state and an ambiguous/omitted response deny it. Hidden is not erasing:
the #152 gateway separately rejects hidden/erasing **public** publishing
in its own Firestore transaction. These guards don't grant access or replace
the existing verified owner, recipe version or worker lease checks.

Firestore emulator 1.19.8: 3 new + 7 adjacent tests, all unskipped.
The test slices call the actual claim and finalization functions; synthetic
PNG bytes are only for the private finalization fixture. An older job cannot
finalize after erasing begins, quota/job/review are unchanged on denied
fresh claims, and an unrelated owner remains unaffected. Run on a local
multi-project emulator with any demo project as command default:
`POINTIFY_V2_EMULATOR_PORT=8952 PYTHONPATH=.. python -m unittest -v test_expert_writer_fence_emulator test_firestore_claim test_read_recipe_slot`.

This closes these two source seams only. Do not infer live deployment,
all privileged writer quiescence, or retirement completion. Before any
erasure mutation, audit every enabled provider/legacy/pruner/repair path,
inventory the deployed revisions, coordinate rollout and verify drainage
of old writers. The atomic retirement receipt from #173 is still missing.
No credentials, Auth operations, deletion, route, config, deploy or app work.
