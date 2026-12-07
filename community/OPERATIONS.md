# Community pilot operations and public-launch gates

This is a proposed operational design, not a deployed moderation system. The closed Spark pilot remains disabled until an administrator explicitly enables it. No scheduled worker, paid service, billing account or privileged client is introduced.

## Reports and moderation

A member reports one published design through its private reports/{uid} document. The author cannot read other members' reports. Never publish reports, reporter identities, contact details or internal moderation notes. Reports are untrusted allegations; an administrator reviews the actual design and available context before acting. An administrator may hide content or revoke membership using authorized administrative tools. The kill switch disables admitted access if the pilot cannot be safely operated.

Before inviting members, designate a responsible moderator, publish reporting/contact instructions and a clear acceptable-use policy (including copyright, harassment and harmful content), and establish a realistic review process. A user-facing block/ignore mechanism for creators, comment moderation and a removal/appeal channel are required before public UGC release. Do not claim automated moderation or a guaranteed response time.

## Account deletion and retention

An account deletion request must be accessible even when the community is disabled. Authenticate the requester or verify ownership through a documented support process. The administrator first revokes membership, then hides the member's designs and removes public profile data. Remove the member's comments, stars and reports on other designs, and remove the subcollections and icon payloads of the member's own designs. Firestore parent deletion is not recursive. Inspect for remaining references; retry incomplete deletions and retain only the minimum information required for a documented lawful retention purpose. Remove the Auth account last, so recovery and retries remain possible until data cleanup completes. Never delete the local Android library as a side effect of community deletion.

During the pilot keep design slots terminal until all associated data is removed by a trusted administrator. Before slot reuse, verify descendants and any future index/ranking references have been removed. Previously exported/downloaded designs cannot be remotely recalled.

No account deletion UI, automated cleanup, identity verification workflow or moderation queue is implemented yet. Establish these and validate deletion against a disposable emulator before a public launch.

## Rankings and quotas

Do not accept client-written counts, download totals or ranks. A member's one-star document is a distinct vote, not evidence of a unique real person. Counts obtained from privileged scans may be expensive in Firestore reads and vulnerable to collusion. For the closed pilot, use chronological/category browsing without leaderboards. Do not introduce a paid function or a recurring aggregation job to work around Spark quotas.

Possible future option: administrator-curated, explicitly dated snapshots from trusted scans of actual published designs and eligible stars, with a strict read budget and a separate rules-protected ranking path. This is a design option, not a promise of real-time popularity or fraud resistance. Download-based ranking needs a trustworthy metric and privacy review before implementation.

## Launch checklist

- [ ] Emulator validation of rules, batch operations, cross-account access and cleanup.
- [ ] Supported Auth method and App Check verified with Galaxy Store/sideloaded builds.
- [ ] Separate Spark project, no billing attached, quota and kill-switch verification.
- [ ] Explicit opt-in, public/private data notices, creator attribution, reporting, blocking and account/data deletion.
- [ ] Native import validation, offline behavior, caching and bounded queries.
- [ ] Store UGC/privacy review, moderation ownership, abuse testing and human approval before enabling access.

No production or public release is authorized by this document.
