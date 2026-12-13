# Bounded vector star orphan census — isolated demo only

This #61 / #174 follow-up is read-only, hard-pinned to a dedicated loopback
Firestore demo. It never starts cleanup, removes records, accesses live
accounts or modifies Rules, IAM, routes, app, deployment or #95.

- Firestore does not recursively delete descendants. A normal query of the
  `stars` collection group only sees existing star documents; an already
  missing `designs/{parent}/stars/{actor}` can still have descendants.
- The census walks top-level `designs` with bounded
  `ListDocuments(showMissing=true)` and the Firestore page token. It projects
  only owner, slot and status, at most eight roots. An orphan descendant can
  make its missing vector ancestor appear as a phantom row. A present parent
  must match the stored owner and canonical `{uid}_{1..10}`; a missing root
  has **unknown** ownership even when its ID looks canonical. Unknown or
  mixed paths are reported and not used to infer owner.
- For each valid candidate, the point read is only the exact subject
  `stars/{uid}` and asks only for `createdAt`, never arbitrary reaction data.
  The strong `listCollectionIds` call with page size one checks that exact
  path even if its document is absent. The result distinguishes an observed
  existing star with descendants from a missing star with orphans. The
  parent-scope label does not prove that historical child content belongs to
  the account, and the routine never lists or reads the descendants.
- A returned cursor means more observations are required. Unknown layout,
  bad/repeated cursor, explicit finding, or interrupted inventory means this
  scope remains unresolved. The pinned emulator returns a valid empty terminal
  page after a full-page token, so exhaust the token rather than assume the
  preceding full page was last. Even an exhausted clean scan is not whole-account
  absence: it covers only the top-level vector lane and needs a proven
  historical schema, consistent catalog time/write fencing and separate
  social/archive scopes before use in any real lifecycle. Strong collection
  listings and point read are not atomic with each other; no real attestor
  is supplied.

Reproduce with Firestore emulator 1.19.8:
`--host 127.0.0.1 --port 8952 --project_id demo-pointify-star-orphans --single_project_mode true`.
From this directory:
`FIRESTORE_EMULATOR_HOST=127.0.0.1:8952 PYTHONPATH=.. python -m unittest -v test_vector_star_orphan_census_emulator`.
Only fixtures seed/reset synthetic documents. The census itself is read-only.

API references: [ListDocuments](https://docs.cloud.google.com/firestore/docs/reference/rest/v1/projects.databases.documents/list),
[ListCollectionIds](https://docs.cloud.google.com/firestore/docs/reference/rest/v1/projects.databases.documents/listCollectionIds).
