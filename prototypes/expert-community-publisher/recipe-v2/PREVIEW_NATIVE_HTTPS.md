# Native Preview visibility server contract (unmounted)

This is a source composition option, not a host entry point. Do not enable
without a trusted host HTTPS adapter, revocation-aware Firebase auth, authenticated
fresh Google attestation status, and separately verified Preview storage,
admission/TTL, and caller/data ownership and attribution dependencies.

`POST /v2/community/account/visibility/challenge` takes exactly JSON
`{"action":"hide","expectedRevision":"7"}` and returns only `{"challenge":"…"}`.
`POST /v2/community/account/visibility/issue` adds only the 43-character
`challenge` and up to 8,192 base64url-character #195 `evidence`, and returns
only `{"ticket":"…"}`. For `review`, pass `"expectedRevision":null`.
`restore` takes the same canonical decimal string as `hide`. Both requests
use the unchanged Firebase bearer in the Authorization header, no account fields;
native cleartext or client-asserted forwarded TLS must not be accepted.
Do not retry an `issue` with a consumed nonce; request a new one when appropriate.
The existing GET/POST visibility route and final `X-Pointify-App-Proof`
contract are unchanged. The only proof accepted on that header is the ticket,
never the raw envelope. A reserved challenge is bound to bearer/owner/action/
revision and consumed before attestation; the final mutation still consumes the
scoped ticket atomically with visibility in #188.

The Python factory uses the exact JDK21/JPype1 1.8.1 process if separately
initialized by a trusted post-fork worker. It cannot launch a JVM, read a
request-sourced status object, or inject fixture roots. The JVM factory uses
only official upstream Google roots, with exact approved signed versions parsed
from attestation. It supports a single signing cert as required by #188's
independent exact certificate gate; replacing that with silent multi-key scope
is not allowed. Caller supplies an authenticated revocation snapshot less than
one hour old; this code does not provide or configure a Google fetcher. Keep
status, cert enrollment, ingress routes, provider changes and physical-device
acceptance separate from the source review.
