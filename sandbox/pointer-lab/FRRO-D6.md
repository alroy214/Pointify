# D6 — framework resource refresh diagnosis (implemented, runtime pending)
## Evidence so far
D4 transport: 47976526609 passed resource registration, lookup, rollback for both custom PNGs.
D5a: 47978836268 failed actual visual ring gate (0 expected pixels), although lookup and setting rollback succeeded.
D5b: 47979809229 confirmed VECTOR_CURSORS=true, VECTOR_A11Y=true, pointer_arrow_vector is the vector XML resource, and both fabricated overlay lookup changes/restoration succeeded. Visual ring gate still failed (0 expected pixels). These do not establish whether system_server actually saw new drawable data, or whether its cache was reloaded. Do not rerun D5 unchanged.

## Source findings, exact Android 16 tag
- PointerIconCache.getLoadedPointerIcon loads through its retained system/display Context and theme. handleSetUseLargePointerIcons and handleSetPointerScale clear the icon map and call native reload only on effective value change.
- OverlayManagerService.executeAllRequestsLocked -> updateTargetPackagesLocked -> updatePackageManagerLocked; the subsequent ActivityManager notification runs asynchronously on FgThread and only when affected packages are nonempty.
- ActivityManagerService.scheduleApplicationInfoChanged explicitly sets updateFrameworkRes when the package list contains android, calls ProcessList.updateApplicationInfoLOSP and schedules display/window overlay callbacks. This does not guarantee system context resource replacement.
- ActivityThread.handleApplicationInfoChanged has a special system-context branch guarded by android.content.res.Flags.systemContextHandleAppInfoChanged(). The aconfig flag is fixed read-only and boot-time. Probe it, do not alter it.
- ResourcesManager.applyNewResourceDirsLocked redirects eligible ResourceImpl instances to new keys. This is distinct from clearing PointerIconCache.
- ActivityManagerShellCommand.runUpdateApplicationInfo accepts user ID followed by package names and calls scheduleApplicationInfoChanged. Explicit test command: cmd activity update-appinfo 0 android. This is an existing AOSP shell command, not a guarantee of refresh and not an advertised public app API.
- ResourcesManagerShellCommand supports cmd resources dump <PROCESS>; AMS resolves process and asks its ApplicationThread to dump resources. Capture diagnostics by live system_server PID; unavailable/empty output must be labeled unavailable, not evidence of stale resources. ActivityThread logs asset paths added/removed when observable.

## Next run: one disposable API36 AVD, no hook/restart/policy/flag modifications
1. Read and log live resource flag, cursor flags, baseline settings, process PID and Enforcing. Record cmd activity help and cmd resources help. Abort if target absent.
2. Positive control without FRRO: change supported pointer_scale (vector A11Y confirmed) and visibly verify scale changes, then restore the exact original value (including absence) and verify the original arrow. Record dimensions and mask; failure means reload/measurement not validated. Preserve screenshots/logs.
3. For each custom asset, register/enable target pointer_arrow_vector; verify lookup. Capture framework process resource diagnostics before/after. Execute cmd activity update-appinfo 0 android, wait for bounded observation, collect ActivityThread asset-add/remove logs and resource dumps. Then trigger verified scale change/restore and require expected design pixels. Do not accept command exit 0 as visual success.
4. Unregister each overlay, explicit appinfo refresh again, restore settings and verify original arrow, exact settings, PID, Enforcing. Collect every phase even on visual failure; positive and negative gate self-tests first. No production changes.
5. Interpret: positive control fails = inconclusive reload test; positive control succeeds and custom pixels appear = new end-to-end evidence; positive control succeeds but custom pixels absent = D6 negative. Resource dumps/logs may narrow cause, but absence of evidence is not proof of stale context. If still negative, pause root-only approach unless a new mechanism is supported by source. No speculative flag changes or restarts.

Sources:
https://android.googlesource.com/platform/frameworks/base/+/android-16.0.0_r1/services/core/java/com/android/server/input/PointerIconCache.java
https://android.googlesource.com/platform/frameworks/base/+/android-16.0.0_r1/services/core/java/com/android/server/om/OverlayManagerService.java
https://android.googlesource.com/platform/frameworks/base/+/android-16.0.0_r1/services/core/java/com/android/server/am/ActivityManagerService.java
https://android.googlesource.com/platform/frameworks/base/+/android-16.0.0_r1/services/core/java/com/android/server/am/ProcessList.java
https://android.googlesource.com/platform/frameworks/base/+/android-16.0.0_r1/services/core/java/com/android/server/am/ActivityManagerShellCommand.java
https://android.googlesource.com/platform/frameworks/base/+/android-16.0.0_r1/core/java/android/app/ActivityThread.java
https://android.googlesource.com/platform/frameworks/base/+/android-16.0.0_r1/core/java/android/app/ResourcesManager.java
https://android.googlesource.com/platform/frameworks/base/+/android-16.0.0_r1/core/java/android/content/res/flags.aconfig
https://android.googlesource.com/platform/frameworks/base/+/android-16.0.0_r1/services/core/java/com/android/server/resources/ResourcesManagerShellCommand.java

Implementation: D6 uses vector pointer_scale 1/default -> 2 -> exact prior value, verifies 3 scaled and 3 restored frames against 3 original frames before any FRRO. Explicit update-appinfo for each activation and removal, bounded resource dump/ActivityThread observations; fixed 65-second overlay active window, extended relative mouse stream. Three positive-control self-tests plus previous four visual self-tests. Diagnostic dump availability does not determine visual success. Workflow restricted to D6 branch, one AVD.
