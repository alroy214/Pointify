# Reversible Community account visibility — vector and profile slice

This source-only draft is not an available UI feature and does not change any
deployed rule, backend, production service, account, backup, secret or billing.
It complements Expert V2 attribution/visibility (#152) and the separate
permanent erasure operation. Do not enable any account visibility endpoint until
the deployment preconditions below are independently verified.

## What the transaction guarantees

- Server derives the UID from the authenticated, email-verified, project-bound
  Firebase principal. The only client inputs are desired state and expected
  revision. Nothing here accepts images, URLs, text, backups or other user data.
- Mobile code and #92 rules constrain vectors to ten owner-qualified document
  IDs. The trusted transactional owner query is bounded at eleven and must
  match the exact ten candidates it read; any historical noncanonical owner
  document blocks the whole operation. There is no partial success state.
- One Firestore transaction writes the two private account gates and transitions
  each published vector to its existing hidden status. The existing status-based
  public listing and sorting remain unchanged. A rule-side account lookup is not
  added to list; the catalogue cannot rely on rules as filters.
- The per-document hold records the revision only and is private because the
  row is hidden. Restore releases only matching held rows still marked hidden.
  Already hidden/moderated rows or drafts never become public from a toggle.
  Deleted/recreated rows do not gain a hold; owners and moderators must call a
  trusted suppress transition to permanently retire an account-held row.
  Any other trusted moderation code must clear the hold in the same write when
  explicitly suppressing it. No public metadata or rating is changed.
- Direct design, legacy icon, public-creator and handle reads are gated; owners
  retain previously allowed access. No unrestricted guest access is added to
  profile metadata. The handle stays reserved and foreign users cannot read the
  reservation. Client handle-name generation must distinguish an unavailable
  generated name from an unavailable service without exposing hidden owners.
- An erasing account or unknown/disagreeing marker fails closed. Erasure must
  establish its vector fence with the same bounded status-transition logic
  before claiming that public data is hidden; an erasing marker alone cannot
  filter the existing broad list query.
- The exact UID gate is Firestore Rules-readable internally only and not client
  readable/writable. The existing trusted Expert marker stays SHA-256 keyed.

## Boundaries and rollout gates

1. Source rules overlay is a review-only patch against the #92 source
   baseline, **not** a replacement for active Preview. Reconcile with active
   rules, self-star changes and #154 erasure fences; verify both match blocks
   remain trusted-only and no broader rule grants unintended access.
2. Audit historical vectors for exact owner ID/slot schema in Preview before
   rollout. The transaction rejects known noncanonical owned rows at runtime,
   not therefore proving all live legacy catalogs are attributable. Resolve any
   historical malformed or orphaned rows first. Confirm the owner index and
   Firestore serializable query/point-read behavior in a disposable demo emulator.
3. Deploy only with owner token authorization, the Rules-side publish fence,
   both exact-UID and hashed markers, and Expert provider owner attribution
   enforced. Verify reads and publication on all providers and which legacy
   mounts exist. Do not enable if old APKs/write paths or other intermediaries
   can bypass gating. Data already copied/offline cannot be recalled.
4. Connect a Preview-only authenticated endpoint to this primitive; surface
   current state and revision, not its marker location. Account UI must not
   claim success until it receives a committed response. Add coordinated tests
   for signed owner, verified other, guest, old APK and both Expert providers.

The portable fake-admin transaction suite covers hide/restore, ownership, loss
of a slot, explicit suppression, racing publication, stale retries, erasing,
unverified requests and fail-closed legacy rows. It is not a rules emulator or
live-endpoint test.

## Verified demo replay

The integrated public guest/verified other/owner demo passed with Firestore
emulator 1.19.8, Firebase SDK 11.0.2, rules-unit-testing 4.0.1, and real
Python Firestore REST transactions on loopback. It asserted direct/guest-feed
visibility, private marker ACL, owner access while hidden, exact same
publication denied while hidden and allowed after restore, and preserved the
initially hidden design. The emulator candidate is a patch of #92 source blob
`4b21f6c8a69badbf67b675c1ae0993c6c4e2507c`, not a proof of active Preview
rules or any live server.

Replay in a disposable directory only:

1. Copy `vector_visibility_demo.py`, `vector_account_visibility.py`, and
   `test_vector_account_visibility.emulator.mjs` there. Copy the #92 rules to
   `original.rules`, verify that blob with `git hash-object original.rules`, and
   create `candidate.rules` with
   `patch --silent -o candidate.rules original.rules < /path/to/vector-account-visibility.rules.patch`.
2. Install only fixture dependencies there:
   `npm install --ignore-scripts firebase@11.0.2 @firebase/rules-unit-testing@4.0.1`.
3. Start Firestore emulator 1.19.8 with
   `--host 127.0.0.1 --port 8921 --project_id demo-pointify-vector --single_project_mode true --rules candidate.rules`.
   Run `FIRESTORE_EMULATOR_HOST=127.0.0.1:8921 PYTHONPATH=/path/to/prototypes/expert-community-publisher node test_vector_account_visibility.emulator.mjs`.
   The Python server transport requires Pillow available; it does not fetch a model.
