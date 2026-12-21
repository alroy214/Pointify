# Owner-only Mint Frame reconciliation (review-only)

This is an unmounted instrumentation path for the exact Preview 1020 source and #602's bounded reader. It does not run from the published Preview 1020 APK and does not release or update an APK.

1. **Compile only, without any account.** In a reviewed fresh checkout use the already-approved Preview configuration in its normal asset directory. Build both locally with the ordinary isolated debug key:

   ```sh
   gradle :app:assembleDebug :app:assembleDebugAndroidTest \
     -PpointifyOwnerMintDiagnostic=true -PpointifyPreview=true \
     -PpointifyPreviewFirebasePath="$APPROVED_PREVIEW_FIXTURE_PATH"
   ```

   This source-set opt-in selects the debug-only adapter bridge and the instrumentation test only. It rejects release tasks, protected signing input and unrelated labs. The default build contains neither bridge nor runner test. Verify exact source, both APK hashes, target and instrumentation package IDs, matching signer certificate, and the instrumentation-only manifest. Do not upload APKs containing private configuration.

2. **Only with separate authorization, in a fresh isolated emulator**, install that exact matched pair; never upgrade or reuse a user installation. Normal Pointify Preview UI opt-in and the existing approved Firebase email/password sign-in flow may establish the verified test owner session. No key, token, credentials, screenshots, or whole account contents may be exported. Do not use or dispatch the one-time publication workflow, reissue Mint's write, or carry an armed publication affordance into a new runner. If ordinary debug credentials/signing cannot use the already-approved Preview configuration, stop rather than reconfigure Firebase or route around restrictions.

3. Preserve the SDK-managed session and run only `com.alroy.pointify.PreviewMintFrameOwnerDiagnosticTest` in `com.alroy.pointify.preview.test/androidx.test.runner.AndroidJUnitRunner` against target `com.alroy.pointify.preview`, with no instrumentation arguments except the fixed class selector. Execution recreates only normal SDK state using the existing config loader, does not start an Activity, validates the same verified UID/handle and reads exclusively its ten exact server paths. It outputs only `not_observed`, `unproven`, or `found|slot|status|createdSeconds|createdNanos|publishedSeconds|publishedNanos`. A matching publication time may identify the native Firebase operation, never a Render original PNG, GitHub gallery revision, or permission to retry.

No live authentication, signing-environment approval, or credentialed dispatch was requested or executed for this draft.
