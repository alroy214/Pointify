# GitHub Files creator page: bounded Preview review bundle (#334)

A creator’s page is GitHub Files Markdown, not a separate generic creator
landing. It shows the current authorized username as the heading and
separate **Regular** and **Expert** sections. Existing exact gallery
captions are used; no invented artwork or author aliases. Both the
title and thumbnail open that cursor's own Markdown page in this
creator's namespace. The individual page shows the exact image and
separate **Download image** and **Download cursor profile** links, and
a relative **Back to creator profile** link. Thumbnail clicks never
point to the download.

- Stable destination once approved: the repo's GitHub Files view for
  `docs/community-creator-previews/<opaque-alias>/README.md`.
- Creator only owns `docs/community-creator-previews/<alias>/cursors/*`.
  Asset bytes are separate, staged for the existing GitHub release
  mechanism under a dedicated `community-creator-gallery` release
  and verified opaque alias+stem asset names. **Do not commit bytes to
  Git.** This namespace does not intersect the hourly top-three gallery
  pruner. The existing top-three global files and requested four rows
  are not rewritten by this operator.
- Reuse the same creator link on each verified global cursor page and
  the per-column Creator Profile row only once the exact real Markdown
  destination and full live listing are checked. The common app/browser
  entry URL and verified Android App Link are separate; this generator
  only supplies the browser Files destination. Do not link the old
  single-title demo or a temporary candidate.
- Written Markdown contains only short currently public display
  labels and opaque asset links. A current file removal does not erase
  prior Git commits or public downloads; neither cursor bytes nor
  identifiers of private accounts belong in Git. Assets are removed
  from the dedicated release on retirement. Current page placement,
  verified Android association, and release assets are not changed by
  this planner.

## One reviewed synthetic creator, local review only

On the existing authorized Preview connection call
`prepare_creator_github_bundle(db, reviewed_permit=..., deployed_cutover=...,
previous=...)`, then `write_review_directory(bundle, fresh_path)`.
The privately reviewed permit is exactly `schema, alias, uid, generation,
enrolledAt`, where enrolledAt is the durable first qualifying public
publish event after the real deployment cutover. Neither the cutover nor
the permit is self-authenticating; obtain enrollment from the reviewed
operator ledger or canonical positive event evidence (not repo content,
chat or an invented timestamp). The prepared public manifest is
`schema, alias, stems` and contains no author UID. No control file,
provenance manifest, raw permit, or credentials are printed or committed.
Everything prepared is local, not a write grant.

The snapshot must attest full eligible inventory for the creator, both
sections, current Auth generation and precise alias/owner provenance.
Older still-public cursors are retained once an alias enrolled after
cutover. A known hide/erasure/generation rotation or item retirement can
remove the current creator subtree and exact owned asset names. Missing
verification, unsupported public data (such as GIF not supported by
the current packager), or a bound reached refuses incomplete output.
Expert-first **review** is explicitly default-off (`allow_expert_enrollment=False`).
An authorized operator running a reviewed synthetic fixture may opt in with
`allow_expert_enrollment=True` only for the same existing alias authority
`publicCreatorIndexBindings/<alias>`, with its existing owner, generation and
visibility schema, no legacy public index, and `items=[]`. This is the
private pre-pilot state, not a publicly readable old creator card. The
first candidate requires an exact current eligible Expert creation whose
explicit canonical Firestore `publishedAt` matches the reviewed permit;
missing timestamps, inference from document creation time, incorrect owners,
hidden sources, and events before the deployed cutover cannot enroll.
Once a prior inventory is verified, this same alias can render both Regular
and Expert and no longer depends on the original cursor remaining visible.
Current ownership, generation, visibility, and source validity still gate
every rebuild. A malformed/over-bound source remains unavailable.

No writer, jobs, public rules or auth setting are enabled here. The future
existing normal authenticated publication completion hook must create or
reuse the one existing creator alias binding after an eligible real explicit
publication (either Regular or Expert), from the private reviewed canonical
UID/generation and verified receipt, only at/after rollout cutover. Later
publication events of either type must reuse it; never synthesize a second
alias or infer enrollment from a past scan. The operator then uses the one
current owned inventory. Do not change legacy pilot exact-GET behavior.

## Why there is no safe shared issuer yet

- **Regular:** the installed owner flows in `FirestoreCommunityRepository.kt`
  (`publishDraft`, `publishDraftWithIncarnation`, `publishOwnDraft`) commit
  `status=published` and server `updatedAt` directly to the authorized
  `designs/<uid>_<slot>` document. The client receives success, not a private,
  trusted publication receipt containing an explicit creation-vs-reveal
  transition and canonical `publishedAt`. `updatedAt` can change for unrelated
  edits; `createdAt` is a draft timestamp. Neither may be repurposed to enroll
  a creator after cutover.
- **Expert:** the reviewed parallel-operation gateway in #389/#390 has
  an opt-in authenticated `publication_gateway._publish` transaction
  that writes explicit `publishedAt` with the canonical media and ready
  receipt. Its private operation binding is per **publication** and Auth
  generation, not a unique per-creator reservation. #392 waits for and
  verifies that receipt; it does not issue aliases.
- **Shared authority:** the existing `publicCreatorIndexBindings/<alias>`
  key is deliberately opaque and unique per generated alias, not a
  reservation addressed by the account generation. The #353 fixture
  accepts a manually reviewed Vector alias and rejects collisions, but
  two different random keys can both be absent. A transaction that only
  checks for an absent random alias (or rechecks an unchanged owner row)
  cannot prevent concurrent first Regular/Expert events from creating
  two aliases.

A future approved integration must provide both of these interfaces:
(1) a trusted post-commit Regular receipt from a verified real public
transition, matching the explicit Expert event/actor/generation/cutover
contract, and (2) one transactional reservation on the **existing private
account-generation authority** or an already-approved equivalent
owner-generation serialization point, atomically paired with creation of
the existing alias binding. It must read back the winning committed alias
on collision or retry. An opaque alias is never derived from a public
label, raw owner ID, client assertion, scan time, or guessed key. There
is no approved shared reservation field or consumer today. Do not add a
second creator registry or alter private authority/rules from this
read-only draft.

### Smallest next Regular timestamp slice

After review of the complete active Preview `designs/{id}` write rules,
add the timestamp to the existing owner-authenticated `draft → published`
transition in those three app commands using `FieldValue.serverTimestamp()`.
The current owner, slot, validated vector and existing write/generation
checks still apply. The corresponding **existing** rule must require
`request.resource.data.publishedAt == request.time` whenever this field
is first inserted, and allow that insertion only from an owned draft.
Do not allow it on creation, arbitrary edits, a formerly published design,
or hide/restore. Every other write capable of touching `designs` must
retain the same typed field or retain its absence; no legacy backfill.
If older Preview clients must still publish without this new field,
their unstamped publication remains ineligible to enroll a creator.
Missing or legacy inferred dates never qualify as forward enrollment.
An additive `allow` cannot constrain an existing overlapping grant.
[Firebase request-time documentation](https://firebase.google.com/docs/reference/rules/rules.firestore.Request) ·
[Overlapping Firestore Rules](https://firebase.google.com/docs/rules/rules-behavior#overlapping_match_statements).

Until then leave the creator link disabled and the existing published
cursor pages unchanged; a repeatable GitHub review bundle is not a
publication or ownership grant.

## Later publish sequencing, separate from this draft

1. Recheck the exact canonical inventory and old managed manifest under
   the already-approved operator identity; stop on mismatch. Validate
   Git expected base and current dedicated release tag ownership.
2. Upload only newly verified release assets, compare the complete
   remote PNG/profile digests with the local review, and stage an exact
   verified per-alias Markdown PR. Existing assets stay until current
   references are removed. Do not replay an old candidate as current.
3. After current Markdown replacement/removal and verification, retire
   only the previous manifest’s no-longer-referenced files and dedicated
   release assets for this alias. Preserve any other alias and the
   existing hourly/global gallery files. Verify the active paths, not
   whether bytes can still be obtained from a previously saved copy.

This draft does not run the future publisher, create a release/tag,
deploy/merge a branch, or touch live Preview data.

## Current-state local rehearsal, independent of a rollout event

The separate `scripts/rehearse_creator_github_inventory.py` ADC adapter is
read-only by transport (no commit operation), fixes the project and quota
header to the authorized Preview default database, and rejects emulator or
alternate credential paths. On a reviewed checkout using an existing
authorized local account; do not initiate a new login for this command:

    $env:GOOGLE_CLOUD_PROJECT='pointify-community-preview'
    $env:PYTHONPATH="$PWD/prototypes/expert-community-publisher;$PWD/prototypes/expert-community-publisher/recipe-v2"
    py -3 scripts/rehearse_creator_github_inventory.py --approved-public-alias '<exact approved alias>' --output '<new local folder>'

Output is optional and local only; without it the command prints aggregate
current inventory counts and current Pointer 2 proof. Local assets use
relative links and a review watermark, never actual release URLs. Pointer 2
is a title only if its current exact canonical published Vector slot has that
title and verifies the same account/slot/time. Older private records and
untrusted names do not become display labels. This never manufactures an
enrollment time or approves publish; failure returns a redacted reason and
no partial summary. The existing one-child public profile cannot provide
full creator completeness on its own.
