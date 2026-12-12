# Pointify V2 Preview ingress

Both provider adapters mount the same Android path. On Vercel, the retained
path and the same-site rewrite to the Python function are accepted. Render
accepts the direct path. In neither case can the app specify an upstream host
or select a role on the server.

* `POST /api/expert/v2/slots/<slot>/dispatch`: verified Firebase Preview ID token,
  pilot and Community-write policy, no body. The request identifies only an
  existing mailbox slot. A worker can receive the current server-resolved
  receipt, not a receipt supplied by Android.
* `GET /api/expert/v2/slots/<slot>`, job status/review and `POST` publish:
  authenticated owner, unchanged gateway policy and 192-byte confirmation cap.
* `GET /api/expert/v2/catalog` and a public media ID: guest read only while existing
  Firestore policy allows them. No bytes are accepted from Android.
* The raw worker endpoints accept the distinct server-only dispatcher bearer
  when workers are enabled. Render uses one render semaphore for both entry
  points. This value and provider identity do not belong in the APK.

## Default gates

Unset or non-`1` `POINTIFY_V2_PUBLICATION_API` keeps public V2 routes off
on both hosts. The Vercel mount also requires `VERCEL_ENV=preview`. Both
require `GOOGLE_CLOUD_PROJECT=pointify-community-preview` and reject emulator
environment variables in hosted use. A non-`1` `POINTIFY_WORKER_ENABLED`
keeps renders and dispatch off; with gates unset, Render retains its old
verified-model staged health and disabled worker response. No Stable or
production ingress is authorized by these settings.

Enable in separately configured Preview only after both providers have
approved exact native assets, Preview-scoped service identities and a
server-only dispatcher bearer, and Firestore has the reviewed pilot/Community
policy plus tested routing. The existing Vercel OIDC supplier and Render ADC
supplier are distinct. Verify hosted GET and bodyless POST ingress, token issuer
and audience in the Preview project, a non-pilot refusal, one owner-approved
publish, public readback, and backup takeover of the same receipt. Local
adapter runs do not validate those hosted prerequisites.

## Vercel Deployment Protection

A hosted smoke test from Android cannot use a Vercel dashboard session or an
automation-bypass secret in the APK. [Vercel Authentication](https://vercel.com/docs/deployment-protection/methods-to-protect-deployments/vercel-authentication)
is per project on Hobby; [per-preview-domain exceptions](https://vercel.com/docs/deployment-protection/methods-to-bypass-deployment-protection/deployment-protection-exceptions)
are Enterprise or a Pro add-on. Preserve existing protection. If the owner
approves and the project permits, use a separate, deliberately public
Preview-only ingress backed by the Firebase token and pilot checks above.
Alternatively keep the Vercel deployment protected and use the approved
publicly reachable Render gateway for pilot client ingress where that
matches the agreed routing. No protection setting should change automatically.
