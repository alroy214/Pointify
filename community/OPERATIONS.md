# Community pilot operations and public-launch gates

This is a proposed operational design, not a deployed moderation system. The closed Spark pilot remains disabled until an administrator explicitly enables it. No scheduled worker, paid service, billing account or privileged client is introduced.

## Reports and moderation

A verified user reports one published design through the private `reports/{uid}` document. Only the reporter and authorized operators can read it. Operators review reports and may hide the reported design using the existing moderation tools.

The pilot rules now include private one-way creator ignores and private comment reports. Ignore entries are owner-only and must be applied by the future client to gallery, comments and direct preview navigation; they do not restrict otherwise authorized public reads, prevent interaction by another member, or constitute a server-side block. Reported comments may change or be deleted before review; reports are allegations, not immutable evidence. One report per reporter per design for each report type limits unique writes, not abuse overall. A trusted moderator must review and act; no automatic penalties.

The offline `src/moderation-plan.mjs` models three explicit moderator decisions: dismiss a report, hide a reported design, or remove a reported comment. It binds the decision to exact report and target revisions and produces narrow operations, preserving ratings and unrelated documents. A future trusted adapter must authenticate the moderator, re-read all preconditions in a single transaction, set a server timestamp when hiding, and execute the decision atomically with report removal. Normalize Firestore timestamps losslessly (seconds and nanoseconds); do not use millisecond rounding. A changed or missing target requires fresh review or explicit dismissal. Reports are not automatic penalties. No live queue or moderator authorization is implemented. Keep any retention/audit process private and separate; the pilot planner does not retain removed reports.

Before inviting members, designate a responsible moderator, publish reporting/contact instructions and a clear acceptable-use policy (including copyright, harassment and harmful content), and establish a realistic review process. A user-facing block/ignore mechanism for creators, comment moderation and a removal/appeal channel are required before public UGC release. Do not claim automated moderation or a guaranteed response time.

## Account deletion and retention

Accept deletion requests while the community is closed. Verify account ownership, then set an account-deletion hold and disable Auth before scanning. Hide owned designs and remove profile data, handles, reactions, comments, stars, reports, ignore entries, and owned design descendants. Adjust stars transactionally, verify the remaining references, and remove Auth last. The hold remains effective for one hour after Auth removal so previously issued ID tokens cannot recreate content. Retain the hold on failure and retry the same cleanup. The local Android library is unaffected.

During the pilot keep design slots terminal until all associated data is removed by a trusted administrator. Before slot reuse, verify descendants and any future index/ranking references have been removed. Previously exported/downloaded designs cannot be remotely recalled.

The dependency-free `src/account-cleanup-plan.mjs` builds a deletion plan from a complete snapshot. It includes the account-deletion hold, owned designs to hide, transactional star changes, descendant-first deletes, and the Auth UID. Run `node --test tests/account-cleanup-plan.test.mjs` from `community/`.

## Rankings and quotas

Published designs have a rating initialized to zero. A member may add or remove their own unique star only in an atomic operation that changes the rating by exactly +1 or -1. Both rules enforce the pairing. No author self-votes, direct counter updates, negative ratings, or ratings on drafts/hidden designs. The client can sort by rating and creation time, including within a category. No paid function or recurring aggregation is required. Rating measures eligible UID votes, not unique people or download counts; collusion and quota exhaustion remain possible.

For trusted deletion, remove each existing star and decrement the corresponding remaining published design's counter in a transaction; never blindly decrement a missing star. Hidden designs may be recursively removed by an administrator. Administrative operations bypass rules, so verify invariants and test cleanup before live use. Download-based rankings remain deferred.

## Launch checklist

- [ ] Emulator validation of rules, batch operations, cross-account access and cleanup.
- [ ] Supported Auth method and authorized access verified on stock, rooted and unlocked devices using Galaxy Store/sideloaded builds; no device-integrity requirement. Quota-abuse risk reviewed and accepted.
- [ ] Separate Spark project, no billing attached, quota and kill-switch verification.
- [ ] Explicit opt-in, public/private data notices, creator attribution, reporting, blocking and account/data deletion.
- [ ] Native import validation, offline behavior, caching and bounded queries.
- [ ] Store UGC/privacy review, moderation ownership, abuse testing and human approval before enabling access.

No production or public release is authorized by this document.

## Device-neutral admission hardening

Guests can browse or download published designs when both `enabled` and `publicReadEnabled` are true. Firebase-authenticated users with verified email can participate when both `enabled` and `writesEnabled` are true. Legacy membership approval and expiry fields have no effect. Firestore still enforces ownership, private profile interactions, schema validation, and trusted account-deletion holds. Device state and distribution channel are independent of authorization.

## Manual quota containment

Only administrators can change `config/community`. Set `writesEnabled` false to pause normal mutations while preserving reads. Set `publicReadEnabled` false to close guest browsing while preserving verified-user reads. Set `enabled` false to close catalog reads and ordinary writes for everyone. Owner cleanup and verified creator hiding in read-only mode remain available where the rules permit. Monitor the Firestore Usage dashboard during Preview. The switches do not implement a per-user limit.

## Trusted administrative rehearsal

`src/admin-rehearsal.mjs` executes reviewed moderation decisions in a demo Firestore transaction with exact timestamp revisions, and rehearses deletion against known pilot paths with admission revoked and the disposable demo globally disabled. It adjusts each surviving rating in a transaction, deletes descendants first, verifies remaining known references and returns the Auth-removal step as pending. It uses only rules-disabled emulator fixtures; it refuses non-demo project IDs. Not a live administrator tool: no real operator authentication, Auth removal, retention/audit workflow or production scan guarantee. Tests cover stale moderation decisions and repeated deletion; no actual account is deleted.

## Local Preview account administration

`npm run admin:local -- pointify-community-preview inspect UID` remains a read-only scan of known Community data, not an erasure audit. The legacy Preview `delete-account` command is disabled: its old scope excludes private cloud backups and Expert data, so it could remove Firebase Auth while leaving account data. Do not run a previous checkout or copied script as a substitute. Keep taking deletion requests through the normal privacy/support process; use the separate verified erasure workflow only once it is authorized and ready. The old cleanup is available solely for the explicitly confirmed disposable emulator rehearsal (`npm run test:admin`). No change to ordinary sign-in, moderation or inspection.


## Activation and rollback

Use [ACTIVATION_RUNBOOK.md](ACTIVATION_RUNBOOK.md) for the staged approval, incident response, rollback and reopening procedure. It is preparation only; both live Preview switches stay false. This runbook supersedes any earlier suggestion to enable both switches immediately: first approve and verify a read-only window, then separately authorize writes.


## Local Preview report moderation (26.2)

Authorized local operator only, exact Preview or disposable demo, using ADC/IAM (no key in repository or APK). Find an exact report path in the private console. From community/, inspect with:
```sh
npm run admin:local -- pointify-community-preview inspect-report design DESIGN_ID REPORTER_UID
```
Use kind comment for comment reports. Output is private local review material: report details, exact Firestore updateTime revisions, and target metadata/text. Review the actual icon/content and context in the authorized console; the inspection output does not include image bytes. Do not paste report content or UIDs into public GitHub. The conservative CLI ID format supports generated Firebase UIDs and design IDs consisting of letters, digits, underscore or hyphen; other identifiers require manual review.

After a human review and explicit owner authorization, close both community switches in the maintenance window. To hide a reported design, pass the exact revisions printed by inspection and exact confirmation:
```sh
npm run admin:local -- pointify-community-preview moderate design DESIGN_ID REPORTER_UID hideDesign REPORT_REV TARGET_REV CONFIRM:pointify-community-preview:design:DESIGN_ID:REPORTER_UID:hideDesign:REPORT_REV:TARGET_REV
```
For comment removal use kind comment and action removeComment; for dismissal use action dismiss and replace TARGET_REV with "-" in both places. No automatic penalty. Transaction rechecks both switches, report and target revisions (nanosecond document updateTime, not application field), then applies only the planned hide/delete and removes that report atomically. Design rating and other reports remain unchanged. If stale, missing, permissions fail or any unknown condition occurs, stop and inspect again. Do not reopen automatically. The tool refuses Production and mixed live/emulator mode. Local CLI review and demo tests are not live authorization, a moderation queue, legal/retention compliance or an actual Preview moderation action. Human operator must review and record necessary private evidence and disposal dates per policy before execution.
