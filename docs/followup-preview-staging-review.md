# Follow-up Preview staging (review only)

This change introduces no executable Actions route. The current workflow cannot safely
activate staging from a new branch on a branch-name match alone. The combined Preview
draft number and immutable final head are not approved/configured here.

## Narrow workflow diff to review after the remaining live dependencies pass

1. Add a distinct, default-false manual input on the protected default workflow. No
   `pull_request`, `pull_request_target`, generic draft, or signing workflow path. Run the
   identity gate from the trusted default workflow revision, not a checked-out PR script.
2. Resolve the one approved same-repo PR, current head ref, and exact released base ref
   with read-only GitHub access. The base is
   `integration/pointify-post-1020-preview` at `297b8ea7c00c82e93b5c9086f3bd2daa38c683a6`;
   the only permitted candidate source branch is `integration/pointify-epic-followup-preview`.
   Require the reviewed exact PR number and full final SHA from the operator-controlled
   approval record (not dispatch input alone); exact refs and PR metadata must still match.
   The checker in this change is a pure, unhooked review contract for those assertions.
3. Obtain the nonsecret Android Preview client configuration only after the gate in a
   dedicated protected Preview staging environment, if the owner provisions one with a
   reviewer and a default-branch-only deployment rule. Do not borrow signing credentials,
   editor sessions, Firebase writer tokens, or the signing environment. Keep the existing
   legacy workflow predicates untouched. Missing environment, approval, config, or exact
   candidate package evidence is a blocker; never fall back to broad repository variables
   for this new path.
4. Stage only the fixed Preview project/package with the trusted copy of the existing
   packer, passing named sync, direct Expert visibility, and Images paging independently
   as explicit true only when their backend gates passed. Do not enable legacy Render
   routing. Do not run candidate code in the protected configuration staging job. Compile
   the reviewed exact commit with the staged public client asset in an unsigned, unprivileged
   job; assert exact bytes and expected flags in the APK, separate from live behavior.
   Recheck the ref lease before designating any output as the combined candidate. No
   stable publishing, no change to the existing default app, no broad profile exposure.

Source fixtures cover gate identity and opt-in only. They prove no deployed Firebase
capability. Live acceptance remains separate: exact verified-account named profile
read/write with local preservation; exact Expert owner/job/digest hide-and-republish
visible from guest; and an authenticated-owner or public guest path as applicable with
paged 25+older cursor assets. The creator inventory separately requires its real trusted
alias/section transport and authorization; staging these flags cannot supply it.
