# Verification

Pointify uses automated Android checks and separate physical-device validation. A successful emulator run is not proof that Samsung's OEM pointer APIs work on every Galaxy firmware.

## Automated checks

- Gradle build, Android Lint and unit tests.
- Instrumentation on Android emulators, including navigation regression coverage.
- Dedicated signing and certificate checks before distributing permanently signed APKs.

The signed [Preview 67](https://github.com/alroy214/Pointify/releases/tag/pointify-stable-preview-47714374719-2) passed the [PR checks](https://github.com/alroy214/Pointify/actions/runs/47714381511) and [preview publication](https://github.com/alroy214/Pointify/actions/runs/47714374719) for its exact source commit. The [main release](https://github.com/alroy214/Pointify/releases/latest) is distributed independently.

## Physical-device checklist

Record the device model, Android version, One UI version and Pointify build when reporting results.

- Native Apply and Restore across apps.
- Contextual pointer shapes and force-stop persistence.
- DeX and external-display scaling.
- Samsung Multi Control, including pointer transitions and click accuracy.
- Touch and S Pen input remain unaffected.
- Reapplication after restart when explicitly enabled.

Independent simultaneous scaling for different displays is not yet supported by the implemented engine. Wider firmware compatibility remains under evaluation.
