# Community pilot operations and public-launch gates

This is a proposed operational design, not a deployed moderation system. The closed Spark pilot remains disabled until an administrator explicitly enables it. No scheduled worker, paid service, billing account or privileged client is introduced.

## Reports and moderation

A member reports one published design through its private reports/{uid} document. The author cannot read other members' reports. Never publish reports, reporter identities, contact details or internal moderation notes. Reports are untrusted allegations; an administrator reviews the actual design and available context before acting. An administrator may hide content or revoke membership using authorized administrative tools. The kill switch disables admitted access if the pilot cannot be safely operated.

The pilot rules now include private one-way creator ignores and private comment reports. Ignore entries are owner-only and must be applied by the future client to gallery, comments and direct preview navigation; they do not restrict otherwise authorized public reads, prevent interaction by another member, or constitute a server-side block. Reported comments may change or be deleted before review; reports are allegations, not immutable evidence. One report per reporter per design for each report type limits unique writes, not abuse overall. A trusted moderator must review and act; no automatic penalties.

The offline `src/moderation-plan.mjs` models three explicit moderator decisions: dismiss a report, hide a reported design, or remove a reported comment. It binds the decision to exact report and target revisions and produces narrow operations, preserving ratings and unrelated documents. A future trusted adapter must authenticate the moderator, re-read all preconditions in a single transaction, set a server timestamp when hiding, and execute the decision atomically with report removal. Normalize Firestore timestamps losslessly (seconds and nanoseconds); do not use millisecond rounding. A changed or missing target requires fresh review or explicit dismissal. Reports are not automatic penalties. No live queue or moderator authorization is implemented. Keep any retention/audit process private and separate; the pilot planner does not retain removed reports.

Before inviting members, designate a responsible moderator, publish reporting/contact instructions and a clear acceptable-use policy (including copyright, harassment and harmful content), and establish a realistic review process. A user-facing block/ignore mechanism for creators, comment moderation and a removal/appeal channel are required before public UGC release. Do not claim automated moderation or a guaranteed response time.

## Account deletion and retention

An account deletion request must be accessible even when the community is disabled. Authenticate the requester or verify ownership through a documented support process. The administrator first revokes membership, then hides the member's designs and removes public profile data. Remove the member's comments, stars and reports on other designs, incoming/outgoing ignore entries and comment reports targeting the member, and remove the subcollections and icon payloads of the member's own designs. Firestore parent deletion is not recursive. Inspect for remaining references; retry incomplete deletions and retain only the minimum information required for a documented lawful retention purpose. Remove the Auth account last, so recovery and retries remain possible until data cleanup completes. Never delete the local Android library as a side effect of community deletion.

During the pilot keep design slots terminal until all associated data is removed by a trusted administrator. Before slot reuse, verify descendants and any future index/ranking references have been removed. Previously exported/downloaded designs cannot be remotely recalled.

The dependency-free `src/account-cleanup-plan.mjs` models deletion against a complete disposable snapshot. It returns a membership revocation, owned designs to hide, paired star/counter changes (including hidden designs), descendant-first deletes, and the Auth UID to remove last. It is a pure planner, not a trusted adapter or execution engine. Run `node --test tests/account-cleanup-plan.test.mjs` from `community/`. Do not execute a stale plan: revoke admission before scanning, re-read each star and parent in a transaction, retry conflicts, verify descendants and remaining references, then remove Auth and the inactive membership record when safe under the retention policy. Keep the member denied on failure. Unknown or incomplete snapshots are not supported. No account deletion UI, live cleanup, identity verification workflow or moderation queue is implemented yet. Validate the future adapter against a disposable emulator before a public launch.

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

All clients are untrusted, regardless of Root, bootloader state, OS or installation source. Require a Firebase-authenticated, verified email and an explicit administrator-issued membership (`active: true`, `expiresAt`: future Firestore timestamp), plus the global enabled switch. Existing membership documents without an expiry are denied until reviewed and migrated by an administrator. Start with a small time-limited pilot. Revocation and expiry stop new admitted operations, but do not erase cached/exported copies or prevent denied requests from consuming rule evaluation resources. Existing owner cleanup exceptions remain. This is not per-user rate limiting; repeated allowed reads/writes and rejected requests can still exhaust Spark quota. Do not open public admission until the residual risk and operational controls are reviewed.

## Manual quota containment

Admin-only `config/community` boolean fields: `enabled` and `writesEnabled`. Start with both false. When a reviewed pilot is approved, set both true. If writes spike, set writesEnabled false while preserving admitted reads; if reads spike or abuse is widespread, set enabled false as well. Owner profile/comment/ignore deletion and admitted creator hiding remain available where applicable; users cannot change the switches. Reporting through Firestore is paused in read-only mode, so provide the documented support channel. Existing cached data remains on clients. Monitor the Firestore Usage dashboard manually during the closed pilot; use provisional review at 70% of the daily read/write allowance and freeze the affected operation class by 85% if sustained usage threatens the limit. These are operational thresholds, not automatic alerts or quotas. Denied requests and rule dependency reads may still consume resources; no hard per-user read or write limit is claimed. Review before public launch.

## Trusted administrative rehearsal

`src/admin-rehearsal.mjs` executes reviewed moderation decisions in a demo Firestore transaction with exact timestamp revisions, and rehearses deletion against known pilot paths with admission revoked and the disposable demo globally disabled. It adjusts each surviving rating in a transaction, deletes descendants first, verifies remaining known references and returns the Auth-removal step as pending. It uses only rules-disabled emulator fixtures; it refuses non-demo project IDs. Not a live administrator tool: no real operator authentication, Auth removal, retention/audit workflow or production scan guarantee. Tests cover stale moderation decisions and repeated deletion; no actual account is deleted.

## Local Preview account administration

`npm run admin:local -- pointify-community-preview inspect UID` performs a read-only known-schema scan; `npm run admin:local -- pointify-community-preview delete-account UID CONFIRM:pointify-community-preview:UID` requires verified request, owner approval, authorized local ADC/IAM and both community switches explicitly false. The command refuses Production and mixed emulator/live mode, disables membership/Auth, adjusts stars transactionally, removes known descendants, rescans, removes Auth last then inactive membership. No automatic reopen. Run only with a single authorized operator and maintenance window; no concurrent admin edits. Scan cap 5000 known documents; unknown schema, quota errors and partial failure require review. Keep admission revoked on failure and retry idempotently. No private credentials in Git or APK. `npm run test:admin` runs disposable Auth/Firestore only. Before live use verify ADC/IAM, support identity workflow, retention/audit policy and actual Preview dry run; this is not public self-service deletion. Moderation still uses verified demo transactional rehearsal and authorized manual console actions pending a separate live review. Reference: https://firebase.google.com/docs/admin/setup .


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
