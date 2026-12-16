# Preview render-lane bridge

For the isolated Pointify Preview pilot only. Android talks to the existing
Render public ingress using Firebase Preview credentials. Catalog, private
review, and explicit publication continue on Render under their existing
policies. This adds an optional Render → Vercel compute hop, not ingress
redundancy. Render Free cold starts still apply. This adds no keepalive, account,
paid feature, or automatic retry service.

## Default and prerequisites

Keep `POINTIFY_VERCEL_BRIDGE_ENABLED` unset to preserve existing behavior.
After the exact same bridge source is deployed to both approved Preview
providers, the following settings are read only on the Render side:

- `POINTIFY_VERCEL_BRIDGE_ENABLED=1`, only together with the existing approved
  `POINTIFY_WORKER_ENABLED=1` and `POINTIFY_V2_PUBLICATION_API=1`.
- `POINTIFY_VERCEL_PREVIEW_ORIGIN`: the single reviewed, exact HTTPS Vercel
  deployment origin at `*.vercel.app`, with no path, query, or fragment.
- `POINTIFY_VERCEL_AUTOMATION_BYPASS`: the existing approved Vercel automation
  bypass value for that isolated project. Sent as the provider's dedicated
  header only. Do not request a cookie or include it in a URL.
- `POINTIFY_VERCEL_PRIMARY_WORKER_KEY`: Vercel Preview's separately configured
  server-only worker bearer. It is distinct from the automation value and from
  any Android Firebase token.

These values do not belong in Android, Git, chat, logs, or browser URLs. No
Vercel Deployment Protection setting is changed by the app/adapter. Enable
only after verified separate Preview service identities, policy, worker
health, and owner authorization. Before enabling, confirm Render shows
ready, rejects an unauthenticated raw worker request, and leaves public V2
ingress disabled when its own opt-in is off. If bridge availability fails,
clear only its opt-in and verify readiness again; retain worker protections.

## Wire and failover

The relay sends only server-derived owner, slot, job ID, and a SHA-256 over the
exact Firestore slot path and update time. HTTPS uses the one allowed origin
and fixed worker endpoint, no redirects or original request headers.
The Vercel worker recomputes the same binding before claiming the render.
The trusted raw worker request remains limited to 384 bytes and still requires
its non-Android bearer. The public Android dispatch remains bodyless.

The primary is tried first for a new verified, eligible receipt. A timeout or
an upstream error does not authorize a second render. Render rereads the
trusted job and can render as backup only if a durable backup queue or expired
primary lease authorizes it, or a previously authorized pilot pause allows a
new backup admission. Review/publish do not use the bridge.

Test with a disposable verified pilot receipt. Record the provider and lease
generation, ensure an unreviewed asset is not public, explicitly approve it and
compare review and guest media hashes. An operator-paused receipt demonstrates
the backup lane, but not expiry of the same primary lease. The latter requires
an actual controlled failure or expired primary lease, never a user-supplied
fault flag. The local bridge integration tests simulate that transport
boundary and use real pinned model and isolated Firestore; actual service
deployment, TLS/protection policy, hosted identity and quotas are separate
verification.
