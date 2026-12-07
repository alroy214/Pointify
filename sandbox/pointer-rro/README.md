# Pointify #27: isolated RRO sandbox (experimental)

This is not the Pointify add-on and not a production build. It is a standalone reproducible experiment with a real overlay APK generated locally, an explicit device probe, and an emulator-only install/enable/restore loop. No Gradle or Pointify app changes; no network permission, input capture, accessibility service, privileged daemon, root-manager module or production signing key.

## Run

Requirements: Python 3, JDK 17, Android SDK with platform-tools, build-tools and a recent platform; a disposable AOSP userdebug/eng emulator API 30+ with a mouse. Snapshot before starting. On Windows use `py -3` in place of `python3`. From this folder:

```
python3 sandbox.py --sdk PATH_TO_ANDROID_SDK build
adb devices
python3 sandbox.py --sdk PATH_TO_ANDROID_SDK --serial emulator-5554 probe
python3 sandbox.py --sdk PATH_TO_ANDROID_SDK --serial emulator-5554 experiment
```

The probe is read-only. The experiment uses a deliberately conspicuous magenta ring PNG to replace only android:drawable/pointer_arrow, via a dynamic RRO. AOSP pointer_arrow_icon.xml references that drawable. The script signs with an ephemeral test-only key. The experiment builds its own fresh APK in a temporary directory; the separate build command is optional and produces an APK for inspection. It restricts writes to a userdebug/eng emulator, user 0, and refuses an existing sandbox package. No reboot, adb root, remount, framework modification or SELinux changes are attempted. The experiment does not accept external APKs. Ctrl+C normally runs cleanup; power loss, timeout or a second interruption may not. Discard the snapshot if restoration cannot be verified.

## Acceptance / evidence

Record baseline, overlay enable/lookup outcome, actual cursor in launcher and Settings, app-specific text/resize cursor behavior, display changes, restoration and whether a restart was needed. A successful lookup or enable is **not** proof that the native pointer changed; cache or window semantics can prevent it. A policy denial is a valid negative result: do not weaken policy to make it pass. No targetName is guessed; overlayable policy may reject this test. API 29 is not covered by this experiment. No Shizuku or root implementation yet.

Manual recovery on the same disposable emulator:
```
adb -s emulator-5554 shell cmd overlay disable --user 0 com.alroy.pointify.sandbox.overlay
adb -s emulator-5554 uninstall com.alroy.pointify.sandbox.overlay
```

Source reference: https://android.googlesource.com/platform/frameworks/base/+/master/core/res/res/drawable/pointer_arrow_icon.xml
RRO reference: https://source.android.com/docs/core/runtime/rros

Status: source prototype only. Compilation, signing, runtime and cleanup have not yet been verified on an Android SDK/emulator. Keep isolated from #23/#30. Do not merge into main as a production feature.

## Automated RRO trial
CI now tests the signed disposable RRO APK on one mdpi API35 emulator. It verifies enabled state, resolution to the test drawable, uninstall and original lookup; no visual cursor check is claimed. The earlier FRRO scalar registration and cleanup succeeded, but binary FD registration repeatedly failed in IIdmap2; the RRO avoids that specific file transport. No overlay policy override, remount or physical-device installation. A policy rejection is a valid negative experiment.
