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
