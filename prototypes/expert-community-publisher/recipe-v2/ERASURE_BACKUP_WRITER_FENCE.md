# Preview backup write fence — Rules overlay only

Exact #95 Android backup adapter blob `72777eaa1fd184a986dff8d75ac15dd8df38bf63`
reads the verified owner's copy from
`pointifyPrivateBackups/{uid}/snapshots/current` and uses transaction
create, update, or delete on the same leaf for cloud save/removal. Restoring
downloads those bytes to the app; this overlay does not change the read
permission or local storage. The #92 source blob
`4b21f6c8a69badbf67b675c1ae0993c6c4e2507c` has no backup rule, so the
companion backup mock is explicitly a **demo baseline**, not a copy of or
replacement for the live Preview rules. The demo vector baseline is #92 with
the #155 source-only patch applied.

## Rule integration

- Insert `backupAccountCanWrite(uid)` into the database rules scope and
  **conjoin it to every existing allow condition permitting create, update or
  delete of the canonical leaf**, keeping existing config, ownership and
  schema predicates. Firestore combines overlapping allows with OR: adding
  a new deny match or a second allow does not fence legacy routes.
- Preserve exact sparse owner read access. Absent gate, visible state and
  reversible hidden state retain the original write behavior. Erasing or
  malformed gate denies all three writes, including a client transaction
  started before the erasing marker committed. The user cannot read or
  change the trusted gate; test that all overlapping matches also deny it.
- #159 atomically writes `communityVectorAccountVisibility/{uid}` with the
  canonical vector/Expert fences. This rule uses only that private server
  document, never a client-provided marker, custom UI state, job status,
  auth claim chosen by the requester, or data in the backup body.
- Firebase server/Admin SDKs and service account IAM bypass Security Rules.
  This demo **proves that bypass still exists**. Audit all privileged paths
  and ensure they are disabled for backup writes or check the exact owner
  fence in the same writer transaction. Keep #160's
  `writes_quiesced` callback false in any real environment until client
  Rules, all privileged writers, and in-flight operations are verified.
  This draft intentionally does not add or enable a real attestor.

## Disposable emulator replay

Use SDK 11.0.2, rules-unit-testing 4.0.1 and Firestore emulator 1.19.8,
`--host 127.0.0.1 --port 8943 --project_id demo-pointify-erasure --single_project_mode true`.
Create `vector-demo-base.rules` from the exact #92 blob by applying #155's
`vector-account-visibility.rules.patch`. Run
`FIRESTORE_EMULATOR_HOST=127.0.0.1:8943 PYTHONPATH=.. node test_backup_writer_fence.emulator.mjs`
from this directory with that file and dependencies available. Only synthetic
fixtures are used. The Node case invokes the actual #159 trusted transaction
through a demo-only Python bridge and never touches a live account.

No Firebase deploy, live lookup, account removal, app change, IAM grant, billing,
or production action is represented by this source draft.
