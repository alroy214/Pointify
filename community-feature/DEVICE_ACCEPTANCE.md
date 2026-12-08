# 26.11.9 — signed Preview physical-device acceptance

Prepared test matrix; not executed. No independent demo app, no new APK or cloud changes. Use the actual integrated Pointify Preview package com.alroy.pointify.preview with the registered persistent Preview signing certificate. Verify exact APK digest/commit, Android version, installation source, Google services availability and test account admission status. Record device categories rather than personal device IDs, UIDs, passwords or tokens. Do not modify a device, unlock a bootloader, install root or disable security to satisfy a row. If a category is unavailable, mark NOT TESTED.

## Required environments

| Device / configuration | Purpose | Status |
| --- | --- | --- |
| Stock supported Android phone, Google services | Signed install, email and Google sign-in, baseline functional behavior | NOT TESTED |
| Rooted supported Android device | Equivalent admission and gallery behavior, no root detection | NOT TESTED |
| Unlocked bootloader without root or supported custom ROM | Equivalent email auth and admission; Google provider only where available | NOT TESTED |
| Samsung tablet / DeX (including external display) | UI layout, input, navigation, preview and local studio regression | NOT TESTED |
| Same signed package updated from previous Preview | Signature/update continuity and local library retention | NOT TESTED |

An available device can cover multiple rows if its actual configuration is recorded. Sideloaded signed Preview is a valid test path; Galaxy Store distribution-specific checks remain for release. Google sign-in availability is not guaranteed without Google services; email fallback must remain available. No attestation, root, bootloader, store-license or device identity requirement.

## Ordered test cases

Run A–D closed; E–H only in the separately approved controlled windows in [activation runbook](../community/ACTIVATION_RUNBOOK.md). Use test designs/accounts only.

| ID | Check | Pass condition |
| --- | --- | --- |
| A | Install/update signed Preview, cold launch, offline and opt-out | Existing local designs and pointer behavior unchanged; local studio usable without authentication; no unintended community network activity before explicit opt-in |
| B | Email sign-in, invalid password, cancellation, sign-out, verification refresh | Expected identity and generic safe errors, no password/token logged; verified email reflected after refresh |
| C | Google sign-in / cancellation where available; email fallback | Exact project and registered certificate work; absence of Google services does not block email authentication |
| D | Closed state and wrong environment | Real client requests denied before admission; no fallback to demo/Production; inspect signed artifact and actual configured project |
| E | Approved read-only window: verified admitted vs unadmitted, unverified and expired | Same server outcome on stock/modified devices; ordinary writes blocked; expected cleanup exceptions recorded |
| F | Approved write window: bounded paging, loaded-page search, draft/PNG/publish/download, stars/comments/reports/ignore | Correct state and validation; no duplicate star; wrong owner denied; native preview never auto-applies; consent and attribution retained |
| G | Rotate, background/resume, keyboard, mouse, touch, tablet and DeX resize, account switch, lost connection | No stale account UI or unintended transfer; recover unknown writes by reconciliation; no pointer/local library regression |
| H | Close service, revoke membership, verified deletion rehearsal and retry | Client denial, no automatic reopen, local library intact; redacted cleanup evidence and known references reviewed |

For each device/case record PASS, FAIL, NOT TESTED or NOT APPLICABLE with reason, signed APK hash, timestamp, observed outcome, and evidence reference. Do not claim root compatibility from an emulator or assume all custom ROMs supported. Re-test failures after fixes. An admitted live window, physical devices, signed integration APK and owner approval are still missing. No activation until applicable acceptance succeeds and the owner approves.

## Exit criteria

All applicable rows on available representative physical devices pass, unavailable configurations are explicitly disclosed and dispositioned by owner; no high-impact unresolved defects, no environment cross-over, no discrimination based on device modification, local studio remains independent. Return Preview to both switches false and revoke test membership after the test. Document closure and actual account cleanup separately.
