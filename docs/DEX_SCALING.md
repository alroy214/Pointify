# Service-free DeX scaling investigation

Status: investigation, not a completed fix.

## Constraints

Keep native Samsung pointer rendering. No foreground/background service, root,
Accessibility, input interception, or new privileged permission without explicit
approval. Preserve ordinary cursor handoff and contextual cursor types.

## Evidence

- Pointify currently invokes Samsung's two-argument
  `semSetDefaultPointerIcon(int, PointerIcon)` API; there is no display parameter.
- CustomCursor 1.2.2/1.2.3 achieved physical size matching by detecting the active
  display from input diagnostics with DUMP permission, and swapping cached native
  icons. That solution depends on a live process and is not atomic per display.
  [Prior investigation](https://github.com/alroy214/CustomCursor/blob/HEAD/docs/SAMSUNG_MULTICONTROL.md).
- AOSP's hidden [InputManager.setPointerIcon](https://android.googlesource.com/platform/frameworks/base/+/HEAD/core/java/android/hardware/input/InputManager.java)
  accepts display, device, pointer ID, and input token. The
  [native implementation](https://android.googlesource.com/platform/frameworks/base/+/master/services/core/jni/com_android_server_input_InputManagerService.cpp)
  rejects the operation unless the pointer is inside the associated window.
  This is not a global persistent per-display registration mechanism.
- AOSP has per-display resources for system icons, but that alone does not
  establish that Samsung's global custom bitmap can be registered separately.

## Next physical verification

1. Install the latest preview from PR #9 after successful checks.
2. Connect an external display; open Customize > Display scaling > Copy display diagnostics.
3. Inspect visible Samsung API signatures and display density/ID. Do not call unknown
   setters blindly. Check firmware implementation and access constraints for promising APIs.
4. If a supported persistent per-display setter exists, test distinct sizes on
   the tablet and external screen, in other apps, after process death, after
   reconnect, and with Multi Control. Verify reset.
5. If no such setter is accessible, report the limitation. A foreground-only
   experiment is not equivalent to a system-wide persistent solution. Do not
   reintroduce DUMP or a Service without approval.

## Acceptance criteria

Different scales on both screens, automatic transitions after Pointify's process
has exited, native pointer and clicks remain functional, no persistent app
service. No claim of completion until these tests pass on the actual tablet.

## Additional source audit

An independently decompiled Samsung framework snapshot corroborates the global
default slot (not a verified copy of the SM-X840 Android 17 firmware):

- [PointerIcon.java](https://github.com/488315/samsung_framework/blob/HEAD/framework/sources/android/view/PointerIcon.java):
  the OEM setter forwards tool type, icon and forced flag to the input service.
- [InputManagerService.java](https://github.com/488315/samsung_framework/blob/HEAD/services/sources/com/android/server/input/InputManagerService.java):
  the default and forced default each have a single PointerIcon field, with a
  separate tool-type field; neither is indexed by display. Forced mode is not
  a second display profile. Global pointer scale updates the system-icon cache.
- [PointerIconCache.java](https://github.com/488315/samsung_framework/blob/HEAD/services/sources/com/android/server/input/PointerIconCache.java):
  system icon caching differs from storage of a custom default bitmap.
- AOSP's [InputManagerService](https://android.googlesource.com/platform/frameworks/base/+/master/services/core/java/com/android/server/input/InputManagerService.java)
  also contains a display-specific accessibility scale path, routed through
  InputManagerInternal, not a public app API. This does not demonstrate scaling
  of Samsung's custom default bitmap.

No suitable service-free global per-display custom-icon registration was found.
Do not invoke the forced setter, modify system settings, or ship privileged
workarounds on the basis of this audit. Next blocker is exact firmware evidence
from the read-only diagnostic included in PR #9, or an authorized local
firmware inspection. Ordinary app permissions remain unchanged.

## Display reference filtering (Issue #13)

Use public Display flags and state to restrict alternate sizing references to the
primary screen and active, public presentation displays; the actual current
screen remains a fallback. Public presentation displays can also be virtual,
so this is a conservative candidate filter, not a guarantee of physical input
routing. Do not infer an independent native cursor registration from it.
Each saved design stores a default scale and optional external override. The explicit Customize action is available even when disconnected; only Apply references depend on connected displays. Legacy global scale values are migrated into existing local designs. Diagnostics
include firmware, density, flags, state, and eligibility of all visible displays.

For device verification, capture `adb shell dumpsys display` and
`adb shell dumpsys input` before connecting DeX, after connecting, during Multi
Control handoff, and after disconnect. Compare stock pointer settings read-only
before and after changing them through Samsung Settings; restore the original
setting through the same UI. No system configuration changes are automated.
Record whether native Apply and Restore work on each screen, whether irrelevant
controls disappear, and whether moving the pointer changes its size. Physical
verification remains pending.

## Simplified editor and actual hardware evidence

The owner measured display 0 density 2.0 and HDMI display 9 density 1.0 on
SM-X840 API 37. Requested bitmaps were 42 px and 18 px for two explicit
references. The owner also confirmed the stock Samsung size control enlarges
the custom cursor on both screens. This does not prove an independent scale.
The UI now has two size controls: effective base size and external multiplier.
Legacy default-scale values are retained internally to preserve saved designs.
Apply automatically uses the display containing Pointify, ignoring old manual
reference preferences. It remains a global native submission, not a mouse
transition listener. Independent automatic native resizing without a service
is still unverified; do not close #13 on the basis of this UI change.

## Conditional foreground prototype: reconnect and handoff

The owner approved the foreground prototype in #13, superseding the
earlier no-service requirement for this experiment. Foreground Apply and
Preview use the app's current display and its saved size override. That lookup
does not require a particular model or firmware. Background pointer tracking is
separate: it first looks for the platform's named pointer-display capability.
The historical device-specific read remains a compatibility fallback only;
it is not the eligibility rule for Apply, Preview, or the named capability.
Only an enabled, applied pointer and distinct sizes on active displays can
start the tracker. A
connection broadcast rechecks the registered displays for up to four seconds
instead of assuming they are registered after exactly one second. If Android
blocks a background foreground-service start, do not bypass it or retry the
denial; a resumed app or a user-initiated tile click can request startup again.
The tracker only swaps one global native cursor when two samples agree on the
new display. Departing or unknown displays do not replace the last known size.

Hardware acceptance: move tablet → external → tablet while
Pointify is not open, reconnect after process death, and repeat with the tile
OFF. Confirm both sizes and clicks, no restart while OFF, and that logs show
whether Android accepted the reconnect startup. Unit tests establish the
handoff policy, not Samsung foreground-start or cursor behavior.

## Regression gate after the #89 tablet failure

The Preview pipeline checks the permission on the installed optimized APK
during its release smoke test. An Android emulator's API level does not
establish that the runtime exposes the pointer-display capability or that
native DeX screen handoff and service notifications work on hardware.

Record device acceptance separately: on the supported tablet with a saved and
applied cursor, connect and reconnect HDMI with distinct display sizes. Check
that Pointify stays open and that the cursor visibly changes size in another
app when crossing both ways. Repeat with notifications denied and then allowed
using the explicit Settings button. Denied must not crash or disable a working
service; allowed must show the service notification while tracking is active.
No notification is expected when no eligible external display is present.
