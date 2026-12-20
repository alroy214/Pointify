# Materialized community library: first source slice, not a cutover

The protected full-library API continues to use its existing exact snapshots. No
existing endpoint mounts or reads a materialized catalog and no host flag lights
one up. Never build or enable a consumer of ready heads until the writers below
are covered and bootstrap completeness is independently verified.

- One fixed private head has a monotonic revision, opaque change marker and
  either a dirty state (no references) or a ready generation with exact ordered
  shard digests/count. Each private generation shard has only safe display
  stems, Regular/Expert kind, genuine date or null, and exact asset digests.
  Readers reject unknown fields, stale generations/revisions, incomplete,
  reordered or altered shards and duplicate stems. A future ready publisher
  must create shards with exists=false and CAS the head after a complete and
  independently current snapshot. Nothing in this change writes ready.
- The Regular Render finalizer's existing authoritative *artifact* transaction
  can now prepare a matching head CAS dirty write alongside its verified
  original PNG/profile and private binding. The reviewed source option is
  unmounted; default behavior and already-finalized retries are unchanged.
  This transaction runs **after** the ordinary Android Firestore publication,
  so it is not coverage for the source mutation itself.
- The Android native community adapter changes Regular visibility in Firestore
  before waking the Render owner reconcile route. Reconciliation proves current
  state but cannot atomically fence the preceding hide/restore. It is not wired
  here. Before serving materialized heads, require a simultaneous dirty epoch
  in the actual allowed source write (or unify ownership with a reviewed
  canonical writer), not merely the later wake.
- The Render Expert gateway now has the same unmounted CAS dirty preparation
  in its actual verified-owner publish and withdraw commits. Existing retries
  prepare no new write. The attested native owner account visibility handler now
  has the same *unmounted* CAS preparation in its ticket-consuming transaction,
  only for actual hide/restore. This does not cover Android direct owner
  visibility or any legacy/admin writer outside that handler.
- Remaining source authorities: native Regular publish and hide/restore;
  Expert visibility authorities; account
  erasure operations, both visibility marker families, owner generations and
  public-gate/config transitions. Uninventoried old app versions or bypassable
  paths are also blockers. All can alter present eligibility. Existing
  sidecars, retained GitHub releases, or a missing change callback are not proof
  a cursor remains public.
- After writer coverage, bootstrap once with an independently trustworthy
  inventory and fence generation, preserve undated rows, and enable a
  bounded exact head→shard→assets read only after proof of completeness.
  GitHub receives only a committed opaque wake, not authority; verify the
  exact fresh head again before staging. No new provider or schedule.
