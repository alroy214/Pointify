# Three-lane synthetic account VERIFY acceptance

Requires exact #159 operation store, #160 backup, #179 vector inventory and its
dependencies, and #180 Expert evidence (including #177/#178). This draft
does not duplicate the sibling modules. It is hard-limited to the genuine
FireStore client/store for loopback `demo-pointify-erasure`, a generated fixture
owner, and the valid #159 VERIFY lease, original generation and synthetic
exclusive-fixture evidence.

The coordinator calls read-only vector and backup observations, then reads the
bound Expert seal/receipt and checks the remaining known public media, owner
count and feed in one Expert snapshot. It refuses unknown/partial attribution,
malformed feed and conflicting or missing bound evidence. The same current
lease, generation and synthetic quiescence are checked before and after the join.

**Not one atomic cross-lane snapshot:** vector pagination and backup inventory
use separate read transactions/list calls by design. The fixture lease/generation
brackets and exclusive writer check constrain this demonstration, but are not
a substitute for atomic or durable real-world verification. A true
`known_public_vector_backup_clear` means only that no residual was observed in
those bounded public/known lanes on the synthetic project. Expert sources and
receipt remain; slots/quota, historical unknown schema, deployed privileged
writers, and Auth are not cleared or asserted. Result is deliberately not the
erasure coordinator's `Verification` type and cannot signify completion.

Run only with the disposable Firestore emulator and exact dependent recipe-v2
modules on PYTHONPATH: `python -m unittest -v test_joined_erasure_verify_emulator`.
Three actual Firestore tests check known scope with untouched relevant neighbors,
a residual in each lane plus unknown Expert ownership, and identity or fixture
writer evidence changing across the join. The observation sends no commits;
only the synthetic setup uses previous demo writers.
