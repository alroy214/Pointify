# Preview Render composition: source-only, no activation

The existing Render start command still calls `create_app()` with no visibility
dependencies, so all visibility paths are absent. Vercel and normal Expert
routes are unchanged. The staged Preview Render source can optionally take an
explicit `PreviewVisibilityDependencies` from a separately approved post-fork
composition root, never from request data or a blanket environment flag.

Require the exact Preview project, no emulator transport, fixed worker PID,
one worker and no preloading. Actual dependencies must provide trusted TLS
origin context, Firebase bearer validation that checks revocation (the Expert
`project_token` helper does **not** provide this), approved exact signed
certificate/version, Firestore admission/TTL/storage policy and a genuine
per-owner attribution readiness check. Existing ADC alone establishes none of
those readiness assertions. This source does not create their credentials,
providers, quotas, grants, route configuration or real activation.

The worker validates that the production JVM bridge is already loaded and only
then starts background Google status refresh. Every ticket issue/use needs both
fresh authenticated status and the existing trusted receipt-storage check. The
status read does not perform I/O; failed or idle stale refresh leaves the
ingress unavailable, not a fallback to permissive rules. Existing #188
transaction remains authoritative for action, identity, nonce, ownership,
attribution, and atomic ticket consumption/visibility.

Package/runtime activation must remain a separate explicitly approved step:
current native Python setup does not stage the compiled JRE/JPype/JAR runtime.
No live TLS handling, Firebase status, signed tablet eligibility, or deployment
is implied by this source patch. The detached offline fixture and joined demo
Firestore evidence are separate from this host glue's local unit tests.
