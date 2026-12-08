# Pointify Community — privacy and participation notices

**Proposed wording for owner approval; not effective or published as a live service policy.** The local-only release policy in root PRIVACY.md is unchanged. Bracketed decisions below must be resolved and the integrated implementation verified before activation.

## Privacy notice

### Who operates Pointify

Pointify Community is operated by Eitan Alroy, an independent developer. For privacy questions, access or correction requests, account deletion, reports or appeals, email alroy214@gmail.com. Any additional legal contact or address disclosure required by applicable law must be resolved before activation.

### Your choice to use Community

Pointify's local design studio is intended to work without an account or internet connection. Community is optional. You do not have to provide account information to create and use local designs. Community requires an internet connection and account information to authenticate you and administer access; if you choose not to provide it, you cannot use Community, but the local studio remains available. Community access during the pilot is restricted to admitted accounts.

### Information and purposes

- Local design files, favorites, imported images, pointer settings and other local studio preferences stay on your device unless you deliberately choose to share a design or export it. No automatic upload of the private library.
- Email address, authentication provider details and account identifier are processed to sign in, verify identity, recover an account, administer admission and secure the service. If you choose Google sign-in, Google handles the provider sign-in process. Password authentication is handled by Firebase Authentication rather than a Pointify-maintained password database.
- Your chosen display name, bio, shared designs, icon image, title, description, category and comments are used to operate the gallery. Published content and aggregate stars can be seen by admitted users. Account identifiers associate contributions with their creators. Your email is not included in gallery documents.
- Individual stars, creator ignore preferences and reports are stored to provide those functions. These records are not publicly listed; authorized operators may access them for service operation, safety, moderation and account deletion. Reports may include text and identifiers needed to review the reported content.
- Admission status, expiration, timestamps and technical service information help control access, maintain the service and address abuse. Firebase may process IP addresses, user agents and other technical/service data for its operation and security.

Pointify does not intentionally integrate advertising, behavioral analytics, input-history collection, location tracking or device integrity checks for Community. We do not sell community data or use it for targeted advertising. These statements require final SDK/manifest and traffic verification before release.

### Service providers, recipients and international processing

Google Firebase Authentication and Cloud Firestore provide account and database services. Google sign-in is optional. Google may process the authentication and service information described above. Firebase Authentication processes data in the United States. The proposed Preview Firestore database is in the European multi-region eur3, subject to console verification; the production location must be confirmed before publication. Other technical service processing may occur internationally under applicable provider terms. Do not interpret the Firestore region as a promise that all personal data stays in Europe.

Admitted community members can access published content and related public creator information. Authorized operators can access information required for support, moderation, security and deletion. Disclosure required by applicable law is possible.

Provider information: https://firebase.google.com/support/privacy and https://policies.google.com/privacy .

### Retention and deletion

Retention policy (30-day response target approved by the operator; detailed retention schedule and operational verification remain pending):
- Keep active account and community records while needed to provide the service. Hidden and draft designs remain stored until cleanup or account deletion; hiding is not deletion.
- On a verified account-deletion request, revoke admission, remove associated community records and delete the authentication account through the authorized operator workflow. Send account-deletion requests to alroy214@gmail.com. We aim to respond within 30 days of receiving the request, or sooner where required by law, and explain any lawful extension or exception. This is a response target, not a guarantee that all provider-side deletion and backup removal will be completed within 30 days. Provider-side retention and backup removal follow provider terms; Google describes Firebase Authentication IP log retention of a few weeks and removal of other authentication information from live/backup systems within 180 days after customer-initiated deletion.
- Retain only information actually necessary for a legal obligation, dispute or security incident, for a documented period; no blanket indefinite retention. Define and review an actual schedule for these exceptional records before launch.
- Uninstalling the app or clearing local app storage is not a request to delete the cloud account. Previously downloaded designs may remain on other devices. Community account deletion does not erase the user's local design library.

### Rights and controls

You may contact the operator to request access to, correction of, or deletion of personal information and other rights that apply under the relevant law, including restriction, objection or portability where applicable. We may verify identity using proportionate means before acting. You may complain to the competent data protection authority. The final notice must identify applicable processing grounds, controller contact and relevant cross-border transfer arrangements after jurisdiction review. Account use and sharing choices are voluntary; explicit publication consent does not substitute for every legally required basis for processing.

### Safety and children

Community's closed pilot is restricted to adults aged 18 or older. Do not submit sensitive or third-party personal information in your profile, images, comments or reports unless necessary for a legitimate report. The approved minimum age applies to Community participation; the local studio's age rating and implementation of the eligibility controls remain subject to review. Security rules restrict access, but no online service is risk-free.

### Changes

We will display the applicable privacy notice in the app and provide a stable public URL. Material revisions will be communicated through an in-app notice before continued Community use where appropriate; obtain fresh consent when legally required. Do not activate Community until the notice and change-notification mechanism are implemented. Effective date: [actual activation date].

## Community participation
Share only content you created or have permission to distribute. Do not post harassment, threats, unlawful or infringing material, personal information about others without permission, spam or deceptive content. Do not manipulate stars, impersonate people, evade account restrictions or deliberately overload the service. Modified clients and devices are not prohibited merely for being modified; the same behavior and authorization rules apply to all users.

Publication requires explicit consent and a separate choice to download/preview. The final sharing license, attribution requirements and any permission to redistribute downloaded designs must be approved before public availability. Reports are allegations, not automatic penalties. Authorized moderators may review reports, hide content, remove comments or revoke access, with appeals directed to alroy214@gmail.com. Participation is subject to capacity and may be suspended during incidents.

Launch gate: confirm implemented behavior, support and deletion process, publishing license, moderation responsibility, retention, verified Firebase settings and relevant store requirements before accepting public users.

## Proposed implementation-aligned terms (owner approval required)

Community members may grant Pointify permission to store, display and deliver their submitted designs to admitted users for the purpose of operating the gallery. Proposed default: other members may download and use designs locally, but no separate redistribution license is implied. Attribution remains visible in the gallery; local imported metadata/attribution handling must be reviewed before release. Removing a submission stops future authorized downloads, not copies already obtained. No sale or transfer of copyright is implied. The operator identity, public email, adult-only pilot and 30-day deletion-request response target are approved. The final sharing license, any additional legally required contact details, storage region, detailed retention and deletion schedule, and effective date remain pending; do not present this draft as a live policy.


## Owner approval and implementation gates (internal; remove from public wording)

1. Owner-approved on 2026-12-08: Eitan Alroy (independent developer), public support/privacy email alroy214@gmail.com, Community pilot age 18+, and a 30-day deletion-request response target. Confirm mailbox operation and any additional legally required operator/contact disclosures before activation. No residential address has been approved for publication.
2. Remaining owner decisions: detailed retention/exception schedule and sharing license; implement and verify age eligibility and deletion-request handling before activation.
3. Verify Firestore location, authentication provider behavior, merged manifest, SDK data processing and opt-in network behavior; confirm applicable laws, legal bases and transfer safeguards. Review actual deletion and reporting routes, consent/notice versions and Galaxy Store requirements before publishing.
4. Keep local-only root PRIVACY.md unchanged until integration. No claim that this draft establishes legal compliance.

Official review sources (checked 2026-12-08):
- Firebase privacy and security: https://firebase.google.com/support/privacy
- Galaxy Store distribution guide, sections 2.6 and 3.1: https://developer.samsung.com/galaxy-store/distribution-guide.html
- Israel Privacy Protection Authority duty to notify: https://www.gov.il/he/pages/duty_to_notify
- European Commission data protection information: https://commission.europa.eu/law/law-topic/data-protection/information-individuals_en
