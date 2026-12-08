# Pointify Enabler

Optional native pointer extension for Pointify, not a second editor. Main Pointify owns designs and continues to work independently without root on compatible Samsung devices. Enabler is a separate APK and needs an existing working Vector (API 102) privileged environment. Both APKs must have the same permanent release certificate. Enable is independently versioned; initial v1 is verified against signed Pointify 0.2.25. Main stays on its own development version sequence. The Preview package is not supported.

## Initial physical target and limits

Google Pixel ARM64 user builds on Android API 29–37 are eligible only when the system backend's runtime class, methods, fields and signatures match. Unknown runtimes remain inactive; Samsung's existing native route is not replaced. AOSP userdebug x86_64 emulator testing and the isolated physical S10 Android 12 native hook/apply/restore proof are the evidence base. Physical Pixel testing is out of release scope by owner decision; no claim that every Pixel firmware or Android update works.

## Setup

1. Install signed Pointify 0.2.25 and Pointify-Enable-v1.apk from their respective releases. Do not use debug or preview APKs.
2. In an already working Vector manager, enable **Pointify Enabler** only and select System Framework (system, user 0) and Pointify (com.alroy.pointify, user 0).
3. Confirm your device's existing root recovery method before rebooting. Use that established method, not a generic reboot command if your device requires a different method.
4. Open Enabler diagnostics; check Pointify About for actual host readiness. If inactive, leave the original pointer alone. No automated root setup or scope changes.
5. Apply or restore designs in Pointify, not Enabler. A submitted request is not a guarantee of rendered pixels.

## Disable and recovery

Restore the original pointer in Pointify. Disable only Pointify Enabler in Vector, then reboot using the existing device-specific root-preserving method. Uninstall Enabler after reboot if desired. If startup fails, use the previously verified framework/root recovery method to disable the extension; do not remove unrelated modules or weaken SELinux. The companion does not persist a custom cursor across system-server restarts; lease loss schedules restoration. Keep your existing known-good Pointify release and recovery route.

Enable release artifacts contain SHA256SUMS.txt and use the existing Pointify signing identity. The independent Enable release is tagged enabler-v1 and does not replace the main app's latest release. Release publication requires exact package, signer pin and retained host DEX ABI checks.
