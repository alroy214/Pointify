# Named cursor backup rollout (Issue #61)

**Default off.** This is a Preview candidate, not a live Firebase change.

- Old clients retain exact reads, CAS writes and manual deletion at
  `pointifyPrivateBackups/{uid}/snapshots/current` (schema 1).
- The named bank uses exact sibling `snapshots/named` (schema 2). No collection
  listing. Scoped to the authenticated verified owner and the trusted native
  account-generation document. New app payloads cap at eight profiles and 768 KiB
  total before writing; these limits stay below Firestore's per-document cap.
  The bank uses CAS revision+server timestamp and updates only the selected
  profile within the current verified account. A new login never reconciles into
  the device's global library. Saved/imported local cursors in the active profile
  upload as independent operations, and a remote failure does not roll back a
  local save. An app-private, no-backup durable queue stages the exact cursor
  and image at Save/Import, capped at 16 pending changes/2 MiB per profile.
  Foreground/reconnect resumes only that verified generation and selected scope.
  An identical server cursor acknowledges a lost response without a duplicate
  write. Independent edits stay pending, visibly, without replacing either copy.
  The worker fences and clears queues for the exact accepted deletion owner
  before the backend erasure proceeds.
- New named data is available as an account-only library. Deliberate copy to
  the device uses additive restore. Existing local designs, appearance and
  pointer state are never replaced on login. When the bank is empty, only the
  currently verified account's existing v1 cursor bytes seed the first device
  profile; v1 and device storage are left untouched. Local-only deletion is not a cloud
  delete; whole-account erasure removes both exact leaves.
- The packaged `enableNamedCursorProfiles` flag is false if absent. It is only
  honored for Preview when existing account backup is enabled. The staging
  script only sets it from explicit `POINTIFY_PREVIEW_NAMED_CURSOR_PROFILES=true`;
  it remains omitted from ordinary builds. In Firebase
  `config/privateBackup.namedProfilesEnabled` is also independently false if
  absent. Read, create and update the named bank directly in Firestore. A verified
  owner must already have a trusted Firebase account-generation record; the
  Android app cannot create or rewrite it. After a verified Preview sign-in
  (including a restored session), an absent bank is initialized under the
  create-only transaction and Rules checks. An existing bank is not rewritten.
  On a device with no known selection, an existing bank is shown for explicit
  profile selection before new local saves are uploaded. These changes do not
  upload an existing device library or restore it over the local library.
  If the trusted generation or named gate is missing, setup stops without
  writing a bank or removing any local cursor. Do not make first-time sync
  depend on a rendering service, loosen rules, or substitute the public gallery
  reader for the owner.

### Trusted generation preflight

A permitted read of an absent named leaf is not proof of authorization to
create it: creation checks the immutable account-generation record. A verified
test user and an authorized Firebase operator can diagnose this using the exact
UID, with a metadata-only read of the generation record; do not read or export
private backup bytes. A successful enrollment must use trusted Firebase Auth
creation metadata and check that no account erasure is active. A missing
record may be created only once by an approved trusted writer. A different
existing generation or a cleanup fence must fail closed, never be overwritten.
No deployed non-hosted automatic writer is established by this repository.
The hosted optional route is not a dependency of named profile sync.
- Assemble the staged `firebase-spark-named-private-backup.rules.inc` inside
  the exact currently approved ruleset in the Firestore documents match.
  Replace the canonical current leaf's original combined `allow get, delete`:
  ordinary legacy `get` still needs existing authorization **and**
  `namedPrivateLegacyProofAllowed(uid)`; legacy `delete` retains the existing
  condition. The live rules also have a nested preparation GET/LIST for the
  legacy namespace; update those predicates rather than relying on an OR rule.
  The new preparing worker recognizes and deletes the exact named leaf first.
  Older verified preparation sees it but has no delete permission and stops.
  Do not leave a second permissive GET. Add
  `!exists(.../pointifyPrivateBackups/<uid>/snapshots/named)` to the live
  native Auth-attempt reservation validator (already included in the staged
  auth fragment), and verify the same condition in any independent server-side
  terminal erasure path before enabling. `compose_preview_named_cursor_rules.py`
  prepares a standalone output from an exact digest-pinned export. It rejects
  unexpected or duplicate rules; it never deploys or overwrites the active input.
- Rollout order: compose exact live-source diff; emulator rules matrix on
  synthetic fixtures; verify worker's two-leaf native erasure; approve a signed
  Preview candidate that mounts both the client and named-aware worker; turn on
  both gates only after validation. If old versions enter erasure while the
  named leaf exists, they stop safely and must resume on the named-aware app.
  If rolling back creation/writes, keep the named-aware erase path and terminal
  absence guard until all named leaves are confirmed absent.
- Fixed rule acceptance matrix: anonymous/other/unverified owners denied;
  disabled ordinary access denied with named absent or present; same-generation
  own named get/create/update allowed only under both guards; stale generation,
  oversize/cross-leaf schema and skipped revision denied; old v1 get/save/delete
  ordinary still work alongside named; native fence stops writes, owner worker
  reads/deletes exact named first, verifies both absences; old proof/auth
  reservation denied until named absent; revoked or foreign worker denied.
