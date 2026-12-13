# Joined known-scope account erasure coordinator (disposable only)

This is one actual #159 `account_erasure.advance` worker fixture with no live
entrypoint or Auth adapter. It reuses exact hash-pinned source of the #190
vector/social/backup workers, extends the exact #193 profile/handle helper
for the explicitly guarded `fixture_...` owner, uses #197 and #207 Expert
cleanup and runs #181 as an independent verification view. No owned UID enters
a request or configuration, and fake Auth is only a generation proof.

Known root allowances are opt-in solely for this closed, same-project
disposable cohort: vectors, private backup, profile and handle roots can
still contain neighboring records. Existing per-collection schema/ownership,
lineage, lease and writer tests stay in place. Any unknown root still refuses
before a destructive step. Step interruption after private cleanup and before
mailbox cleanup is replayed by a new coordinator from actual Firestore
checkpoints. The test also seeds and verifies the neighboring profile, handle,
backup and star preservation and correct recalculation of neighbor rating.

Independent VERIFY proves profile + mailbox/receipt absence and #181's known
public/vector/backup scope. It intentionally cannot authorize Auth or operation
completion: the public retirement receipt is still retained by #181's exact
verification contract, and legacy/curated, amount/account quota/privacy logs,
and real writer fences remain unresolved. No scrubbed replacement policy for
the source retirement ancestry was assumed. No actual or fake Auth deletion
is reachable on this worker. No scheduler, live config, Preview, main,
#95 or signing change is included.

Imported existing sources are byte-for-byte checkout copies:
- `erase_owned_vector_leaves_demo.py`: `88c421b60995368bf1c4f39056c75827bad45a64` from `test/demo-owned-vector-leaf-erasure`.
- `erase_neighbor_vector_stars_demo.py`: `e63cb8bad4168018e9f4797b8b2c0ab89762345b` from `test/demo-neighbor-vector-star-erasure`.
- `erasure_private_backup.py`: `51e1d0ee974d2cb7b03bd664afb34f35b4a320cb` from `fix/preview-account-erasure-backup`.
- `vector_verify_preflight_demo.py`: `10b21db114348a7be3210186ee2c83ed3ffade96` from `test/demo-vector-verify-preflight`.
- `vector_star_orphan_census.py`: `85a8e9d22c3c73b6d693f04aa01f44cfb736a22c` from `test/demo-vector-verify-preflight`.
- `vector_erasure_inventory.py`: `e06b82e35f7fe6a5e14cbb468a6658cbbddca13e` from `test/demo-vector-verify-preflight`.
- `erasure_store.py`: `55ce3fd6ef3a34c8af357ebbbef426a62af08de5` from `905ba065668c89ce155f100d1f6bdef84d90b2c0`.
- `account_erasure.py`: `9fdd7405a2ce7a4da39b62de70c70a63c7205e5c` from `905ba065668c89ce155f100d1f6bdef84d90b2c0`.
- `erasure_identity.py`: `2b7e8358864b69ca5f58b691ae830da6db2fbbc3` from `905ba065668c89ce155f100d1f6bdef84d90b2c0`.

Run with strictly disposable loopback Firestore, publisher directory on
PYTHONPATH, and `python test_joined_known_scope_erasure_emulator.py`; both
expected tests must execute with no skips.
