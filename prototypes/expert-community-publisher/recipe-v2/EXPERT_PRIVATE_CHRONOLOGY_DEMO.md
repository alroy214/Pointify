# Preserve private Expert attribution until public evidence is sealed

This isolated #61 demonstration uses the actual #159 demo lease and exact
#177 receipt/#178 independent fixture pin/#180 seal. It makes no coordination
or order change to #154 and adds no write, cleanup, worker task or route.

- Existing early EXPERT_PENDING phase cannot authorize deletion of jobs and
  private reviews that anchor the publication evidence. The read-only
  observation explicitly says preserve, even with the correct lease.
- Only the valid EXPERT_PUBLIC lease for the original generation can observe
  narrow rehearsal eligibility. It requires the #177 bounded same-version
  job/review proof, actual absent owner media/count/feed references, the
  independent #178 fixture pin and an exact #180 seal bound to the original
  receipt version, all in one read-only transaction. Changed or absent
  provenance, unknown state, or mismatched lease/generation remain blocked.
- A later VERIFY lease is a different phase and cannot use this helper as
  permission to discard evidence. A positive result means the specified
  precondition for a synthetic future step was observed, never that anything
  was removed. Jobs, reviews and the receipt remain; independent absence,
  all other private/legacy/quota and Auth coverage are still unverified.

Runs only on exact loopback demo Firestore, genuine #159 store and generated
synthetic owner. The caller's trusted preflight is independently checked
against the fixture pin; there is no live authority, app work, deploy or
end-to-end erasure. Subject scope is limited to the original bounded
public-ancestry set, not every private job or recipe slot.

On the #180 disposable emulator with exact #159 dependencies on PYTHONPATH:
`python -m unittest -v test_expert_private_chronology_emulator test_expert_retirement_seal_emulator`.
