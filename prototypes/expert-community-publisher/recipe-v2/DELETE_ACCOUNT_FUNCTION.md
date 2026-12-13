# Guarded Pointify Delete Account backend function (unmounted)

This is the separate account-erasure callable, not Hide/Restore. An HTTP
integration may invoke it with method, bearer and raw request body, and map
the returned status/code to a non-cacheable response. There is no route,
Firebase function registration, deploy hook, credential provision, or scheduled
worker. No enablement flag can be supplied in a request. Firebase Spark is
unchanged, and this code does not imply any Functions service is active.

Only POST with exact UTF-8 JSON
`{"action":"delete_pointify_account","confirm":true}` expresses intent.
Unknown keys, supplied UID/operation IDs, duplicate keys and nonboolean
confirmation are refused. The native app must require its own explicit
destructive consent and fresh reauthentication before calling any eventual
route; this declaration is not a substitute for native UX.

The production-shaped Preview factory with no runtime prerequisite provider
returns unavailable without Auth or Firestore calls. A future application
composition may supply a **trusted, server-side** inspector only after actual
writer fencing, scoped data adapters, independent absence verification and
conditional Auth-last handling exist. `Readiness` is the interface to such an
inspector, not evidence that one exists; never use a hard-coded true inspector
outside this disposable fixture or forward values from a client/config toggle.

On an allowed request, #158 verifies revocation, exact Preview scope,
actual signed recent auth_time and current enabled verified account creation
generation. #159 and #154 start an idempotent, UID-derived operation with
that pinned generation under its trusted transaction. The internal key and
generation are never returned. A fresh initial start can durably create
erasing markers and hide exact canonical vector rows; **that is why it stays
disabled until prerequisites exist**. An idempotent replay returns only
`202 deletion_pending`, never complete. This function never runs a cleanup
page, invokes Auth delete, schedules work or claims later completion.

Open rollout dependencies include profile/handle/legacy residual ownership,
full trusted/client writer fencing and deployed generation coverage, Expert
private receipts/slots/quotas and unsupported historical lanes, end-to-end
independent VERIFY and the exact generation-safe Auth-last adapter/readback.
The current platform and approval scope do not authorize real enabling.

Local proof on exact #159 loopback `demo-pointify-erasure` with generated
fixture UIDs and fake verified contexts, not calls to Firebase Auth. Run
`python -m unittest -v test_delete_account_function_emulator test_erasure_identity`:
the second module uses mocked Admin SDK only. No customer account is tested.
