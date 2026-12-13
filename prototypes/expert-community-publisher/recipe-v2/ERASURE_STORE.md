# Preview erasure: durable access-controlled operation store

This source-only draft implements #154's Firestore operation and worker lease
contract on #158's verified account generation. It does not mount an HTTP
route, call Auth deletion, implement account cleanup, open a Firebase project,
modify rules, or change a running service or APK.

## Transaction guarantees

- Admission rechecks confirmed, recent, project-bound identity and atomically
  binds the job to the verified user's Auth creation time. The active job's
  exact UID is private, used only for the configured cleanup adapters.
- As in #155, the canonical vector inventory is bounded to ten exact UID/slot
  records plus a bounded owner query to reject legacy noncanonical records.
  The same transaction hides current published vector rows (and releases any
  reversible restore holds), and writes exact-UID and hashed erasing markers.
  The public broad vector list continues using the indexed status; no rule
  lookup is added to the list predicate. The vector migration or malformed
  legacy record is not guessed. Overlapping writes must still be rejected by
  the required Rules fence and all trusted writers.
- Lease acquisition and save/complete use Firestore transactions and document
  version CAS. At most one current worker may hold the 120-second lease. The
  server clock gates expiry, and Firestore stores a digest, not the lease token.
  Allowed transitions advance exactly one stage, advance an internal sortable
  cursor in the same stage, or persist the coordinator's bounded retry with
  backoff. A stale or different owner's lease cannot save or complete.
- A future data-cleanup worker must call `assert_current_in_transaction` and
  perform each mutation in that same Firestore transaction. Before any
  destructive worker stage it additionally compares the stored generation
  to the live Auth identity. This proves local database lease ownership, not
  an atomic cross-service guarantee for Firebase Auth.
- After independently verified Auth absence, completion replaces the job
  with a two-field private receipt and drops raw UID and creation timestamp.
  Tombstone/visibility gates last two hours to outlast normal one-hour ID
  tokens. The existing exact indexed marker ID remains only during this
  quarantine; `purge_expired_receipt` atomically removes all three records.
  No billable TTL feature is enabled. A trusted, bounded scan must actually
  call purge in the final system. Blocked active jobs remain fenced until
  reviewed; never expire a stalled job by un-hiding a partial erasure.

## Verified in isolation

Run a disposable loopback Firestore emulator 1.19.8 with
`--host 127.0.0.1 --port 8937 --project_id demo-pointify-erasure --single_project_mode true`.
From this directory run
`FIRESTORE_EMULATOR_HOST=127.0.0.1:8937 PYTHONPATH=.. python -m unittest -v test_erasure_store_emulator test_erasure_identity test_account_erasure`.
Tests generate fake account IDs and use simulated clocks and mocked cleanup.
They exercise real Firestore REST transaction contention, archive/hide,
generation mismatch, stale-worker rejection, exact phase/cursor controls,
retry bounds, private receipt minimization/purge and neighbor independence.
This does not prove active Preview rules or any Auth/network permission.

## Remaining before activation

- Reconcile and test absolute deny for direct client access to operation and
  fence records, and rules/writer erasure fences for all lanes: vector,
  account/profile/social, pending Expert, private backups, trusted worker
  dispatch/finalization, and historical mounts. Deploy #155 visibility rules
  and #152 attribution/fencing only through coordinated Preview review.
- Implement and verify actual per-phase cleanup, data-absence reconciliation,
  generation-aware final Auth action and bounded receipt sweeper. A runtime
  check followed by an unrelated external Auth delete is not transactional;
  use an authorized identity-writer policy to prevent UID recreation while
  the operation is fenced, and stop on any mismatch.
- Connect the future dedicated Preview Admin auth factory from #158 and
  verify explicitly authorized disposable signed accounts only after the
  above. No secret creation or role changes are part of this draft.
