# Neighbor vector stars: paired removal proof, local emulator only

This #61 source draft implements no ingress or real deletion capability.
It accepts only the explicit #159 loopback demo transport, fake current Auth
generation, current worker lease, and positive injected writer-fence
attestation. It modifies no app, #95, live server, cloud accounts or IAM.

- Updates only this account's `designs/{designId}/stars/{uid}` on another
  verified canonical vector parent. The known #92 / #95 star schema stores
  exactly `createdAt` and derives the actor from the authenticated UID
  in the document path; there is no legacy author query field.
- Each collection-group page reads names only, bounded at 8 plus lookahead.
  The cursor is canonical and sorts in Firestore path order under the
  #159 coordinator. The actual transaction matches the same bounded page,
  verifies the leased actor, exact star/parent versions, readable typed
  metadata, and a numeric rating equal to the locally enumerated child count
  (up to 64 names, otherwise fail closed). It never reads other actors'
  star payloads. An exact rating-only CAS and exact authored star delete
  are paired in one transaction. It never deletes a neighboring design.
- Missing parents, malformed counters, unknown schema/path, children of the
  exact star, stale/mismatched ownership, or unproven writer fence block the
  whole page. Replaying a deleted star never decrements twice. Own-design
  stars remain a separate descendants cleanup. This slice does not expose a
  VERIFY result. Collection-group queries cannot reveal already-missing
  star documents with orphan descendants; certify those separately with a
  bounded missing-parent/subcollection inventory before claiming absence.
- Like other erasure slices, strong child-collection preflight is outside
  the transaction and requires verified quiescence of any legacy/privileged
  writer. This draft intentionally does not provide a real writer attestor,
  connect coordinator routes, or implement the remaining descendants,
  reactions/comments/reports, backup, Expert and Auth stages.

Disposable replay (Firestore emulator 1.19.8):
`--host 127.0.0.1 --port 8950 --project_id demo-pointify-erasure --single_project_mode true`.
From this directory:
`FIRESTORE_EMULATOR_HOST=127.0.0.1:8950 PYTHONPATH=.. python -m unittest -v test_erase_neighbor_vector_stars_demo test_erase_owned_vector_leaves_demo test_erasure_store_emulator test_erasure_identity test_account_erasure`.
All seed setup and deletions use fake accounts and local synthetic rows.
