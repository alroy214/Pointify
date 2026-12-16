# Pointify Enabler

Optional native pointer extension for Pointify, not a second editor. Main Pointify owns designs and continues to work independently without root on compatible Samsung devices. Enabler is a separate APK and needs an existing working Vector (API 102) privileged environment. Both APKs must have the same permanent release certificate. Enable is independently versioned; initial v1 is verified against signed Pointify 0.2.25. Main stays on its own development version sequence. The companion recognizes the official signed Preview package through a separate certificate pin. This does not certify physical compatibility.

## Initial physical target and limits

Google Pixel ARM64 user builds on Android API 29–37 are eligible only when the system backend's runtime class, methods, fields and signatures match. Unknown runtimes remain inactive; Samsung's existing native route is not replaced. AOSP userdebug x86_64 emulator testing and the isolated physical S10 Android 12 native hook/apply/restore proof are the evidence base. Owner subsequently confirmed v1 applied the native cursor on a physical Pixel 9 Pro XL (API 37, Vector 2.2 API 102) after correcting the missing Pointify scope. This does not certify every Pixel firmware, or v2 on physical hardware.

## Setup

1. Install signed Pointify 0.2.25 and Pointify-Enable-v1.apk from their respective releases. For Preview, install an official signed Preview APK and an Enabler build that includes Preview support. Debug, re-signed, and unrelated APKs are not supported.
2. In an already working Vector manager, enable **Pointify Enabler** only and select System Framework (system, user 0) and the exact installed app you want to use: Pointify (`com.alroy.pointify`, user 0) or Pointify Preview (`com.alroy.pointify.preview`, user 0). If both are installed, select the intended app explicitly; both affect the same system cursor.
3. Confirm your device's existing root recovery method before rebooting. Use that established method, not a generic reboot command if your device requires a different method.
4. Open Enabler settings from the Vector module settings entry (or Android application preferences when exposed). The launcher icon is hidden by default; the settings checkbox enables it. ADB fallback: `adb shell am start -n com.alroy.pointify.enabler/.SetupActivity`. Open Pointify About and refresh diagnostics to see the last successful host check. If inactive, leave the original pointer alone. No automated root setup or scope changes.
5. Apply or restore designs in Pointify, not Enabler. A submitted request is not a guarantee of rendered pixels.

## Disable and recovery

Restore the original pointer in Pointify. Disable only Pointify Enabler in Vector, then reboot using the existing device-specific root-preserving method. Uninstall Enabler after reboot if desired. If startup fails, use the previously verified framework/root recovery method to disable the extension; do not remove unrelated modules or weaken SELinux. The companion does not persist a custom cursor across system-server restarts; lease loss schedules restoration. Keep your existing known-good Pointify release and recovery route.

Enable release artifacts contain SHA256SUMS.txt and use the existing Pointify signing identity. Independent Enable releases are tagged enabler-v1, enabler-v2, etc. and does not replace the main app's latest release. Release publication requires exact package, signer pin and retained host DEX ABI checks.
