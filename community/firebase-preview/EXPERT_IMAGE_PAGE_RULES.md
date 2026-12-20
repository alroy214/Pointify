# Preview paged Expert Images Rules and operator precondition (#371)

The public response matches the Android `#372` contract exactly: one exact
`communityGalleryImagePages/latest` or a validated opaque page document, with
`schema` integer 1, up to 25 unique exact asset IDs, and an explicit nullable
`next`. No list or writes. The server-side `expertImagePagingEnabled` boolean
is default off, in addition to the existing gallery settings and the client
Preview gates. Old page IDs outside the simultaneously replaced private
current ledger fail immediately, even before deletes. The page can contain
only IDs in that ledger. Neither a page nor the ledger authorizes an asset:
the existing exact asset Rules still check live canonical visibility,
generation, both erasure paths/fences and all owner markers independently.

Compose using an independently reviewed exact current active Preview Rules
export and its SHA-256. The helper refuses overlap and touches no existing
bytes outside its insertion. Inspection must still rule out broad ORed
allow rules. One composed rules compilation/targeted decision check is
required before deployment. Keep production untouched.

## Running automatically without changing Render

The current GitHub gallery environment is read-only; do not add Firestore
writes to that workflow principal. An interactive Windows ADC verifies
manually only and is not a reliable unattended runner. Existing hosted
publish and Android direct hide/restore are distinct writers; neither alone
provides a complete trigger. No already approved non-hosted unattended writer
is demonstrated by the current repository.

After approval, the narrow no-new-runtime choice is the existing GitHub
Actions platform with a separate protected Preview writer environment and
separate keyless WIF principal. Bind access only to the exact repository,
expected branch/workflow/environment and exact Preview default database.
Grant no Rules deployment, Auth, secret, admin, billing or production
access. Restrict credential issuance to the protected fixed reviewed checkout
and avoid pull-request-supplied code; serialize runs. Review the distinct
runner separately before using the existing bounded reconciliation
command on a short schedule/catch-up. This is eventual publication, not a
Firestore event trigger. Immediate hide/deletion denial still occurs at the
existing exact asset Rules, without waiting on catch-up.

Firestore server ADC bypasses Firestore Security Rules, and Google Cloud
IAM conditions scope access to a database, not a claimed gallery collection
boundary. Therefore a GitHub ADC writer with those data permissions has real
Preview database write authority: the operator's code constrains its
behavior, not its IAM entitlement. Do not create/activate it without
explicit approval of this residual scope. If that scope is not accepted,
a rules-constrained, separately verified service or operator design is
needed; do not pretend current read-only IAM can do this.

Primary references:
- [Firestore Native IAM](https://docs.cloud.google.com/firestore/native/docs/security/iam)
- [Firestore server credentials and Rules](https://docs.cloud.google.com/firestore/native/docs/security/rules-conditions)
