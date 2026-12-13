# Joined Android Preview Hide/Restore acceptance (local only)

This uses the unmodified Kotlin #183 proof coordinator and #170 gateway,
actual #182 proof state, and the exact #168 WSGI handler with its real #155
visibility compare-and-set on a **disposable** IPv4-loopback Firestore emulator.
It starts a localhost-only WSGI server and a separate Kotlin JVM process.
The proof handshake routes exist only in this fixture, not in any app or deployment.

Use JDK 17, Gradle 9.3.1 libraries, Python, and a disposable
`demo-pointify-visibility` Firestore emulator listening on 127.0.0.1.
Set `FIRESTORE_EMULATOR_HOST` to that emulator, then run:

```sh
bash prototypes/preview-android-visibility/check-joined.sh \
  /path/to/exact-168/prototypes/expert-community-publisher/recipe-v2 \
  /path/to/exact-182/prototypes/expert-community-publisher/recipe-v2 \
  /path/to/gradle-9.3.1/lib
```

Backend fixture bytes are pinned to #168 `c911fc274322a6ff733e3fd84064f42ed68b4756`
and #182 `3326d55ad8619c49aa5a41c2a4f8537333a330e5`. The unchanged Kotlin
sources are inherited from #183 `cd81176ada4fff0b59c46dfa686706b11b52c48e`
and #170 `e7464b1ce5010df218b0dd0dce37921cb1e62909`.

The synthetic provider signs the exact server nonce with a public test-only
HMAC through a separate process, and the Python provider independently verifies
it and binds its claims to the nonce. This proves joint protocol enforcement
and is not evidence of real Firebase token/Play Integrity validation, signing,
or attestation on any device. Real provider selection, registration, HTTPS
Preview ingress, eventual stock tablet acceptance, and shared durable proof
storage require separate verification; nothing in this fixture mounts them.

## Atomicity and rejection

* #168's verifier receives only the ticket and principal, so the fixture parses
  the bounded request using #168's own parser, fixes that request's scope,
  and delegates through a request-local verifier context. It does not pass
  unchecked JSON to mutation. Authorization is independent of caller-provided UID.
* #182 consumes each matching ticket once under its process-local lock. Two
  concurrent copies of the approved Hide demonstrate one success and one denial.
  Signed provider evidence, nonce, actor, exact Firebase bearer, operation and
  revision are bound. Malformed and mismatched requests are refused.
* #155 commits the visibility change under a Firestore transaction. That commit
  is **not** atomic with the process-local proof consumption. A valid but stale
  ticket produces a CAS conflict and is not refunded. Lost response must be
  recovered by fresh review/proof, never retry/replay of the same ticket.
* Accepted flows commit exactly Hide at revision 0 and Restore at revision 1.
  The simulated account switch before attestation makes no visibility request.
  The neighboring publication and private backup are unchanged.
