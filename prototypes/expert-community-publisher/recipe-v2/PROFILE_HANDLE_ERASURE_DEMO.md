# Canonical profile and handle cleanup in the closed-world rehearsal

Synthetic loopback only, extending #190's Delete choreography. The initial
fixture supplies its already-established canonical handle privately; no
request, guessed alias, historical owner, deploy, or wider account path.
Schema mirrored from versioned #92 source commit
`6f33bf67c2265ed9977c14723380c806d9422ae6` (rules blob
`4b21f6c8a69badbf67b675c1ae0993c6c4e2507c`): exact public-profile fields,
bounded avatar pointer or null, optional integer background, bounded doodle,
stored timestamp, canonical profile name, exact uid-only reciprocal claim.
This is a source schema reference, not live Rules or an authorization grant.

Under the exact current #159 PROFILE_HANDLES lease and original synthetic
generation, confirm the pair has no descendant collections, exactly one
matching owner claim and no other profile using the pinned handle or display
name. Read the exact two documents and reciprocal ownership scans inside the
same Firestore write transaction. Both removals use source updateTime
preconditions. Alias, malformed fields, different claimed owner, duplicate
neighbor reference, missing half, or any discovered descendants cause no pair
write. Child enumeration is outside the transaction: an isolated fixture
writer assumption, not proof of live all-writer fencing. No cascade.

Known-absent replay still checks the pinned profile/claim and child/reverse
paths; the independently leased VERIFY step checks absence at those exact
paths again in its read-only transaction, separately from #179 and backup
checks. The one confirmed supported fixture shape may now advance the wider
#190 rehearsal. Nothing here covers historic profile aliases, blocks,
legacy payloads, real Auth, user records, routes, deployment or #95.

Use the synthetic Firestore emulator and exact #190 dependencies as documented:
`python -m unittest -v test_profile_handle_erasure_emulator test_delete_account_rehearsal_emulator`.
