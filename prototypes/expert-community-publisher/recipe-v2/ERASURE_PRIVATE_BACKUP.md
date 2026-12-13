# Exact-owner Preview backup erasure slice

This source-only adapter is narrowly scoped to
`pointifyPrivateBackups/{lease.owner_uid}/snapshots/current`, the single point
read/write in the #95 Android Firestore adapter (source blob
`72777eaa1fd184a986dff8d75ac15dd8df38bf63`). It touches no local APK files,
Android storage, imported designs, Firestore Storage, other user accounts,
profile, Auth, or the public catalog. It does not mount the erasure route.

Before either deletion or absence verification, require the current trusted
worker lease, the same Auth generation pinned in the active job, and positive
internal attestation that every writer to this per-owner backup is fenced.
Fixture callbacks are not live attestations; do not activate with a static
true callback. The transaction then rechecks both server fences and lease as
well as the canonical document version, and removes only that exact leaf.
It never reads the backup blob or passes it to logs.

The strong-consistency bounded shape check outside the transaction (maximum
two records per inventory call) deliberately rejects root documents, alternate
collection/snapshot paths, ghosts with live descendants, nested collections,
pagination, and unexpected metadata. It does not attempt to recursively delete
or interpret unknown backups; an operator must inventory and reconcile any
historical layout before activating. The transactional query validates the
same snapshot and update time, so a change between these reads is rejected.
Firestore's `listCollectionIds` is not itself transactional; controlling all
writers remains mandatory, including old clients and trusted Preview tools.
The synthetic replay verifies an absent current leaf as a no-op, and the
separate VERIFY stage reports the presence of a current leaf without mutation.

## Replay on disposable synthetic data only

Start Firestore emulator 1.19.8 with
`--host 127.0.0.1 --port 8941 --project_id demo-pointify-erasure --single_project_mode true`.
From this directory:
`FIRESTORE_EMULATOR_HOST=127.0.0.1:8941 PYTHONPATH=.. python -m unittest -v test_erasure_private_backup_emulator test_erasure_store_emulator test_erasure_identity test_account_erasure`.
Fixture Auth generation and writer quiescence are simulated. Tests use actual
emulator deletes only for synthetic rows, verify replay/failure preservation,
and check that projected reads do not contain the payload.

The existing lease store is from #159. The coordinator must compose this slice
at PRIVATE_BACKUP and VERIFY with the separate adapters for other categories.
Provide real Auth generation lookup, an independently verified backup write-fence
attestor, and audit historical project schema before enabling this downstream.
No Firebase access, credentials/IAM, deployment, production changes or real
account deletion are included in the draft.

API references: [List collection IDs](https://docs.cloud.google.com/firestore/docs/reference/rest/v1/projects.databases.documents/listCollectionIds),
[List including missing parents](https://docs.cloud.google.com/firestore/docs/reference/rest/v1/projects.databases.documents/list),
[Transactional RunQuery](https://docs.cloud.google.com/firestore/docs/reference/rest/v1/projects.databases.documents/runQuery).
