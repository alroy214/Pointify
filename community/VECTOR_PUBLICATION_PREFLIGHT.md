# Pointify #26: vector-only Community preflight

This handoff does not deploy, change Community availability or modify Android Preview. The Android candidate ([#83](https://github.com/alroy214/Pointify/pull/83), `8b2844b757e34a323ba5e5481aba86ed7bfe40f4`, stacked on #43) and independent Firestore rules ([#92](https://github.com/alroy214/Pointify/pull/92), `00f8ac560b085dffb38d18d4747761c1a05e4d63`) can be reviewed independently. Do not merge the historical backend branch into the app branch to apply rules.

## Wire contract

| Operation | Acceptance |
| --- | --- |
| Verified creator creates a new vector | The app submits schema version 1, slot 1–10, matching owner, `Pointer <slot>`, blank description, category, allowed pointer shape/colors/geometry, `hasImage: false`, draft status, rating 0 and server timestamps. The server accepts the matching empty owner slot when verified writes are enabled. |
| Creator publishes the draft | The app writes only status and server timestamp. The server accepts a vector draft without a leftover icon. No new server flag or client field is needed. |
| Older client tries to publish with an icon | The server rejects image-bearing draft creation and publishing, icon creation/update, and publishing with a residual icon even if the flag was cleared. The new app rejects image-bearing local designs before creating the remote draft. |
| Existing published entries | The metadata schema still supports legacy `hasImage: true`. An already-published icon remains downloadable when permitted by the existing read switch; hiding the parent revokes further reads. Previously saved local copies are not recalled. |
| Existing public Preview | Preserve `enabled`, `publicReadEnabled` and `writesEnabled` exactly. A missing writes switch continues to deny writes, not disable public reads. A missing public-read switch does not silently enable guest access. Never create flags, change Auth/roles, or enable writes as part of this rollout. |

## Local verification, no Firebase login

From `community/`, with a supported Node/Java and the local dependencies installed:

```sh
npm run test:offline
node node_modules/firebase-tools/lib/bin/firebase.js emulators:exec --only firestore \
  --project demo-pointify-community --config firebase.vector-rules.json \
  "node --test tests/rules.test.mjs"
```

The test suite uses disposable demo fixtures. The exact #92 rules were separately exercised with Firestore Emulator 1.19.8: 13/13 groups, including legal vector publication, rejection of image/orphan payloads, legacy guest reads and creator cleanup. The rules-only config references no indexes, services, credentials or live project. It is not an Android build setting.

## Owner-only gate before a live Preview rollout

1. Read back the **active** Firestore rules revision and the existing guest/query/write behavior in the exact `pointify-community-preview` project, `(default)` database. Save the active rule source and release identifier privately for rollback. If live rules differ from the historical candidate outside the vector-only constraints, stop: transplant only the vector constraints onto the active source and rerun the demo suite. Do not replace unrelated live rules, assume Git matches deployment, or take an old Git revision as rollback.
2. Check the app's existing configured Preview on an authorized device: signed-out catalog/read or local-only path as already permitted, sign-in when already permitted, an existing vector and an existing downloadable legacy icon if available. Baseline any missing index or existing failure; do not create indexes, accounts or test records during readback. Get separate owner approval for rules-only deployment and any live write smoke.
3. Only after that approval, use the exact reviewed rules-only config in the exact Preview project (scope `firestore:rules` only), with rollback source ready. Do not use the older combined rules/indexes wrapper for this change. Keep the signing, release, app distribution, production project, Auth and all switches unchanged.
4. Validate active rules revision and repeat the read baseline. If separately approved and writes were already enabled, use one authorized disposable vector draft to create/publish/download/hide; do not probe rejected image writes on a live project. A read regression, unrelated permission change or wrong active revision blocks rollout and calls for restoring the saved rules revision under the approved rollback plan.
