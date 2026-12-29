# Report submission: activation remains blocked

This change is intentionally dormant. The existing Render Preview composition
does not supply a trusted runtime attestation, a deadline-enforcing body reader
or an independently authorized one-private-test plan. Environment switches
alone cannot mount the route. Do not supply synthetic test dependencies live.

Before the single approved private test, independently verify all of:

* Exact Preview origin and existing private Reports App installation scope.
  Verify the signed Firebase Preview actor before reading a bounded request.
  The proxy must reject ambiguous Content-Length / Transfer-Encoding,
  duplicate framing or authorization headers and raw oversized frames before
  WSGI normalizes them. Enforce the body-read deadline at the transport, not
  merely after a blocked read. Verify pre-auth admission across rolling worker
  overlap/restarts and bounded verification/response time. The source-local
  and durable authenticated limits are additional protections, not proof of
  proxy behavior. A one-worker config does not prove absence of overlap.
* Actual deployed Preview rules and service identity: both
  reportModerationNoticesV1 and reportModerationRateV1 must deny all client
  reads and writes (including overlapping permissive match clauses).
  No full Preview rules fixture is present in the reviewed source snapshot;
  no rules have been changed by this branch. Verify the selected native
  client uses the receipt route exclusively, and legacy report write/ingest
  cannot produce a second notification. The current flags are not evidence.
* An independently approved exact actor/design/reason fixture and one
  cryptographically random nonce with a UTC authorization window of at most
  15 minutes. Compute the plan binding with the existing stable HMAC only
  through secure server-side authorization; never log raw actor/design,
  bearer, HMAC, key or binding. The nonce is consumed atomically with the
  report and notice. This is a one-shot test, not general feature activation.
  Any consumed/ambiguous nonce forbids another request; a failed or unclear
  first request cannot authorize a replacement report. After the single test,
  leave the route disabled. Assignment readback is not proof of actual mail.
* Retention and erasure contract: 24h is the receipt eligibility/recovery
  window, not an automatic deletion policy. The canonical report and
  pseudonymous notice/tombstone must be lifecycle-reviewed together. Account
  erasure must fence the reporter and target owner before send authorization;
  an in-flight external HTTP send cannot be retracted. Using the stable HMAC
  and authorized exact report identities, the existing account-erasure path
  must erase canonical report records and actor/target rate buckets, without
  weakening the fence. Existing no-duplicate tombstones and consumed nonces
  must not be removed in a way that allows resurrection. Define approved
  retention/irreversible unlinkability for tombstones and private GitHub issue
  references; hash/HMAC pseudonymization is not itself erasure. No raw identity
  or reason is sent to GitHub. An opaque private issue reference can remain
  linkable while the stable HMAC and original identity are available. No
  unauthorized issue deletion is allowed. Verify finite rate-bucket cleanup
  and approved tombstone/issue retention, including erasure and key migration.
  A missing or old receipt with retained notice fails closed rather than
  creating a duplicate issue. No TTL, cleanup job or polling is installed.
  Current source does not implement the deployed erasure/retention integration
  or prove its persistence guarantees; this is a hard activation hold.

These gates are separate from the local synthetic tests and from the secure
credential mounting task. Do not activate or report real delivery until all
gates and independent review pass.
