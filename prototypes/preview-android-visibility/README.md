# Preview visibility wire conformance

This fixture compiles the exact Kotlin bridge used by the prospective Android
Hide/Restore boundary, and calls the **unmounted** Pointify #168 WSGI handler
over IPv4 loopback. The real #155 compare-and-set runs against a new, disposable
`demo-pointify-visibility` Firestore emulator with #168 synthetic owner, proof,
neighbor and backup fixtures. No app authentication or proof provider is installed.

Run with JDK 17, a local Gradle 9.3.1 distribution and Python. Start a disposable
Firestore emulator listening only on 127.0.0.1 (not any existing shared test
database), and set `FIRESTORE_EMULATOR_HOST` to it. From this repository:

```sh
bash prototypes/preview-android-visibility/check.sh \
  /path/to/exact-168/prototypes/expert-community-publisher/recipe-v2 \
  /path/to/gradle-9.3.1/lib
```

The backend directory must come from #168 commit
`c911fc274322a6ff733e3fd84064f42ed68b4756`. The fixture checks the route,
compare-and-set and emulator fixture hashes before importing them. It exercises
an exact review, Hide and Restore, rejects stale, malformed or noncanonical
requests, mismatched synthetic proof or unverified owner, and confirms local
capability closure on conflict, transport failure and account-binding loss.
It checks that only the two allowed fields cross the Android mutation boundary
and that the neighboring publication and private backup are unchanged.

Future mounting requires a trusted, current verified Firebase Preview session
plus an independent Pointify app-policy proof bound to the same principal.
No proof provider or approved service ingress is wired here. A shipping client
must pin that approved HTTPS service, supply credentials outside request JSON,
disable redirects, bound response bytes, and replace/dispose the bridge when the
authenticated account changes. Permanent deletion is not implemented here.
