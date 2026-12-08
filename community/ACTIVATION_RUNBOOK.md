# Pointify Community — activation and rollback runbook (26.11.12)

Status: prepared, not authorized for activation. This runbook does not change Firebase, ship an APK, grant membership or approve public access. The owner must explicitly approve each live stage. A failed or unknown prerequisite means STOP.

## 1. Record the target and prerequisites

| Stage | Project | Package | Default state |
| --- | --- | --- | --- |
| Closed pilot | pointify-community-preview | com.alroy.pointify.preview | enabled=false, writesEnabled=false |
| Public/production | pointify-community | com.alroy.pointify | not provisioned/approved for live use by this runbook |

Use the exact project ID and (default) database in the console; verify the banner before every write. Preview evidence as of 2026-12-08: Spark shown, eur3 Standard, rules deployed, five composite indexes Enabled, both switches false, anonymous and authenticated unadmitted reads denied, disposable test account deleted. Owner screenshots/transcripts, not independent API readback. Recheck immediately before any live action.

Record these before activation:
- [ ] Owner approval of named environment, exact integrated commit, signed APK hash, scope, tester list, start/end time and operator.
- [ ] Both Spark/no billing and Analytics disabled independently checked; no paid services or App Check enforcement. Preview and Production configuration/signing kept separate.
- [ ] Exact-head relevant CI green, signed host APK inspected (manifest, release DEX, dependencies, opt-in networking, environment and no admin credentials/test endpoints); compare APK size to matched local-only baseline.
- [ ] Native import/export, explicit CC BY 4.0 publication consent and attribution preservation, offline local studio, notice version/age 18+ eligibility, support/report/ignore/delete controls verified.
- [ ] Owner accepts remaining abuse/quota limitations; designates moderator and monitoring coverage; verified support mailbox and retention/deletion rehearsal; privacy/legal and store review appropriate to the intended stage.
- [ ] No unreviewed members; verify exact deployed rules/indexes, config booleans and operator IAM. Production needs its own reviewed deployment and verification; never copy live Preview data or accounts.

## 2. Preview-only staged acceptance

Only after separate written approval for controlled acceptance testing. Use test designs, consenting adult testers, minimum number of accounts, and explicit end time. Proposed sequence (not an already approved pilot size or schedule):

1. Start closed (both false). Verify correct project and no unexpected members. Sign in through the actual signed Preview APK using configured Auth providers; verify email claim, refresh token, confirm denied access before admission. Verify local studio remains functional without account/network.
2. Prepare a minimal time-limited membership for a reviewed UID in members/{uid}: active boolean true; expiresAt a Firestore timestamp later than now and no later than approved end. Keep global switches false until reviewed. Never use an email as document ID or give the client admin credentials. Record UID privately, not in GitHub.
3. Explicitly approve read-only test window; edit both config/community booleans together to enabled=true, writesEnabled=false. Confirm read behavior for admitted verified accounts, rejection for unadmitted/unverified/expired identities, and denied ordinary writes. Owner cleanup exceptions are expected.
4. Explicitly approve controlled write window; set writesEnabled=true only if read-only checks passed and monitoring is available. Publish test designs, download/preview without auto-apply, verify ownership, image limits, star atomicity, reports, ignore and hide, and run physical stock/root/unlocked device matrix. No Play Integrity, store-license or bootloader gate. Test account deletion with approved operator procedure in a closed maintenance window, not while ordinary writes are open.
5. Close immediately on failure or at end: set both flags false, revoke test memberships, confirm client denial, inspect for partial drafts and remove test data using the reviewed procedure. Confirm local-only functionality. Capture redacted results and closeout, not account credentials or tokens.

A closed acceptance window is not public launch. Do not enable broad membership or self-admission. Any public release requires separate owner approval, actual Production environment verification and signed-build acceptance. The current rules enforce administrator-issued membership; public self-service admission would require separate design/security review.

## 3. Incident response

| State | enabled | writesEnabled | Intended effect |
| --- | --- | --- | --- |
| Closed | false | false | Deny normal admitted reads/writes |
| Read-only | true | false | Admitted reads; normal mutations denied |
| Controlled pilot | true | true | Admitted reads and validated writes |

Set switches in a single document edit if possible; verify actual client behavior. Owner cleanup and admitted creator hiding exceptions apply as defined by rules. Reports are paused during read-only/closed operation; route to the reviewed support mailbox. An Auth sign-in may still succeed in closed mode. Neither switch stops all Auth traffic, denied Firestore requests, dependency reads, cached/exported copies or administrator access.

Monitor Usage manually while open, and close when no operator is available. Review at 70% of free daily reads/writes; freeze the affected operation class by 85% if usage threatens quota (provisional thresholds: reads 35,000/42,500; writes 14,000/17,000 based on 50,000/20,000). Also monitor deletes, storage, egress, Auth limits and costs separately; confirm current quotas before launch. These are not automated alerts or a hard rate limiter. Do not enable billing to recover from exhaustion.

- Write spike: set writesEnabled=false, assess read demand; close both if uncertain or unsafe.
- Read spike, unknown client behavior, leaked admin credential, severe privacy/security incident, unreviewed content or broken moderation: both false immediately; revoke affected memberships and restrict compromised IAM/credentials separately. Verify denied requests with a client token, never Admin SDK.
- Preserve only necessary private incident evidence and record times, environment, flags, affected scope and operator. Never paste tokens, passwords, raw email addresses or private reports into public issues.
- For suspected bad rules: close first, compare exact reviewed rules and deployed revision, use tested restrictive rules and explicit Preview deployment authorization if needed. Do not revert to permissive rules or blindly restore old indexes. Production requires separate approval. Disabling the community in the client alone is not a server rollback.
- For faulty APK: stop distribution, close service, use reviewed compatible signed update with increasing version code if needed. Do not assume users downgrade or reinstall. Local designs must survive; no blanket data clearing.
- For deletion/cleanup failure: keep both switches false and target admission revoked; inspect, retry reviewed idempotent operations, verify known references and Auth removal. No automatic reopen.

## 4. Reopening and evidence

Reopen only after root cause review, exact fix and tests, owner approval, restored monitoring and verified config/project. Start read-only and repeat the applicable acceptance checks; only then authorize writes. Do not automatically reopen on quota reset or CI success.

Private operator record: environment, approved commit/APK hash, operator, UTC window, exact switch transitions, membership actions, quota observations, test matrix outcomes, incidents and remediation, owner approval reference. Public GitHub checkpoint contains redacted PASS/FAIL/PENDING and relevant CI links, not personal data.

**Gate remains open until real acceptance and explicit approval are recorded.** This document is a prepared procedure, not proof that Production, a live admitted pilot, legal compliance, rollback or physical-device tests have been completed.

## Community profile/reaction migration

Keep `publicReadEnabled` absent or false in Preview until the owner approves guest browsing. Deploy the exact tested rules to Preview only; no production or billing changes. The migration disables free-text comment reads/writes, adds a fixed Unicode reaction allowlist, unique handle claims and vector/doodle avatars, and permits only published catalog reads when `publicReadEnabled=true` and `enabled=true`. Writes still require verified active membership and `writesEnabled=true`. Test guest denial before opening and guest read-only access after opening. The public offline cache is session-memory only and must be discarded after explicit access denial. Rehearse cleanup of handles and reactions before launch. Legacy profile data must be reviewed/removed before public access.
