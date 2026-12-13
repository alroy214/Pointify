# Owned-vector root removal proof — local emulator only

This isolated #61 prototype never accepts a non-loopback URL or a project
other than #159's disposable demo. It is not an HTTP route, deployed cleanup
adapter, or a statement that the user's account can be erased now.

For the OWN_VECTORS phase, recheck the #159 worker lease, bound original Auth
creation generation and verified writer-quiescence decision. The test
injects these decisions; it does not pretend to attest existing live Rules,
server credentials or an actual account. Use the #169 canonical owner query
(limit 11) and ten exact slot reads in the same transaction. Delete only known
currently hidden/draft no-image vector rows with zero ratings, exact v1 shape,
metadata/envelope, and the document update-time precondition. One unsafe
record blocks the entire transaction; no partial success. Replaying an empty
inventory is a no-op. The VERIFY phase independently reports whether a known
owned root remains; no Auth, profile, handle or local file operation is here.

Before mutation, use a bounded strong `listCollectionIds` read on every
canonical slot, including missing parents. Any star, reaction, payload,
unknown collection or orphan descendant refuses all deletes: Firestore
does not recursively delete a parent. Likewise refuse nonzero counters,
ambiguous aliases/owners, still-published data, old image payloads and unknown
schema. Descendant inventories are not part of the Firestore transaction, so
proof that all writers are fenced remains mandatory and is **not** supplied
by this draft. Exact document checks and version-CAS are transactional.

Use Firestore emulator 1.19.8:
`--host 127.0.0.1 --port 8949 --project_id demo-pointify-erasure --single_project_mode true`.
From this directory:
`FIRESTORE_EMULATOR_HOST=127.0.0.1:8949 PYTHONPATH=.. python -m unittest -v test_erase_owned_vector_leaves_demo test_erasure_store_emulator test_erasure_identity test_account_erasure`.
All persisted rows and deletions in these cases are synthetic. No live
project, credentials, IAM, SDK Auth calls, legacy CLI, deployment or #95.

Actual erasure still requires bounded descendants/social counter adapters,
all client/privileged writer fences, independent whole-account verification,
the generation-aware Auth finalizer and authorized Preview integration.
