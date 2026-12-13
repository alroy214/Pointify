# Google attestation status source (unmounted)

The published [status documentation](https://developer.android.com/privacy-and-security/security-key-attestation#certificate_revocation_status)
specifies a public HTTPS JSON file whose keys are normalized hexadecimal X.509
certificate serial numbers. Its cache lifetime is set by HTTP Cache-Control.
The adapter retrieves only [the official endpoint](https://android.googleapis.com/attestation/status)
using system CA verification, fixed SNI/hostname and path, with no redirects,
proxy selection, credentials, request data or per-device inputs. TLS authenticates
the publisher endpoint; this protocol does not establish an independently signed
feed. The verifier still checks Google trust anchors and app identity independently.

A future approved trusted worker may explicitly instantiate
`GoogleKeystoreStatusCache(enabled=True)` and pass that callable into #198 as
`authenticated_google_status`. It must explicitly invoke `refresh()` outside
request handling; no call to the cache's read method makes a network request.
Refresh is single-flight, clears the old snapshot once attempted, and nil/unavailable
is expected on TLS/status/malformed/framing/network/size/age failures. The cache
honors Google Date/Age/Cache-Control and a local one-hour maximum. Does not remove
expired entries while Google still lists them. Socket waits have per-I/O timeout;
responses exceeding elapsed allowance are discarded. This is not a hard timeout
on the platform's DNS resolver.

This adds no scheduler, route, hostname config, Google sign-in, credentials,
attestation registration, provider activation or deployment. Tests use offline
HTTP fixtures and actual Python TLS config, not device or project data.
