# Joined durable Android Preview Hide/Restore acceptance

This local-only fixture compiles the unchanged Kotlin #183 proof coordinator
and #170 gateway, sends real HTTP to a disposable localhost WSGI server,
and invokes the exact #188 callable through **two real client/service instances**
sharing one disposable Firestore emulator. Challenge and ticket issuance use
different service instances; the two competing mutation calls also hit different
instances. The synthetic provider signs the exact server nonce with test-only
HMAC in the Kotlin process, and the Python side independently verifies it.
These fixture-only routes and controls are not mounted in any app or deployment.

Use JDK 17, Gradle 9.3.1 libraries, Python, and a disposable
`demo-pointify-durable-proof` Firestore emulator listening on 127.0.0.1.
Set `FIRESTORE_EMULATOR_HOST` to that emulator, then run:

```sh
bash prototypes/preview-android-visibility/check-joined.sh \
  /path/to/exact-188/prototypes/expert-community-publisher/recipe-v2 \
  /path/to/gradle-9.3.1/lib
```

Backend files and Firestore transport bytes are pinned at #188
`5abbe8338b688f01ccbbb2c03a12b8839272168b`, which takes atomic consumption
and visibility compare-and-set from #186. The unchanged Kotlin sources are
inherited from #183 `cd81176ada4fff0b59c46dfa686706b11b52c48e` and #170
`e7464b1ce5010df218b0dd0dce37921cb1e62909`. #185's earlier fixture used
process-local ticket consumption; it is not the atomicity claim here.

## Verified transaction boundary

The observer records exactly two successful Firestore commits for Hide at
revision 0 and Restore at revision 1. Each contains four writes: delete the
one-use ticket and change both visibility markers plus the owner's publication,
all in **the same Firestore transaction**. Concurrent copies of one approved
Hide reached both instances and yielded one success and one denial.
Missing account/app verifiers and storage readiness return unavailable.
Failed attribution and stale revision return conflict with no mutation and
**no ticket consumption**. Successful replay returns denial. The user client
still closes its capability on a failed response and re-reviews before another
attempt. Identity changes prevent the native call; neighboring publication and
private backup are unchanged. Read-only review consumes its proof independently;
it does not modify visibility.

## Physical stock-tablet prerequisite, not tested

No actual Firebase session, provider registration, device access, credentials,
or Spark settings were used in this fixture. First eventual physical acceptance
is the owner's stock, unrooted tablet: verify the actual signed Preview app
package and existing certificate against an approved provider, obtain an
independent challenge-bound attestation over the approved Preview HTTPS route,
and test the exact installation channel before enabling anything. This draft
does not establish that the signing fingerprint, issuer, allowed verdict, or
hosting path is configured. A stock device alone is not evidence of attestation.

The [Android Play Integrity standard API](https://developer.android.com/google/play/integrity/standard#request-integrity)
documents a signed request hash. The [official verdict reference](https://developer.android.com/google/play/integrity/verdicts)
explains approved-device and app/install checks, while the [Firebase App Check
distribution guidance](https://firebase.google.com/docs/app-check/android/play-integrity-provider)
distinguishes Play and non-Play installs. A regular App Check token is not a
substitute for the exact challenge binding. No new billing or provider selection
is authorized by this fixture.
