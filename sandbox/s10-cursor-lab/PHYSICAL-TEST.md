# Physical S10 test protocol (#27)

Build 47971094961 passed; artifact Pointify-S10-CursorLab-0.1 (16128496903).
Read-only OEM signature preflight passed on the target firmware; native Pointify 0.2.17 works according to owner. The alternate hook has not run on physical hardware.

Use PowerShell 5.1 with adb and authenticated gh. Pass the local device serial as -Serial (not committed). Run s10-lab.ps1 with -Stage Prepare, then Enable only after confirming a working recovery route, manually reboot, Check, Test (Magenta then Cyan), Disable, manually reboot and Check. Uninstall the separate lab only after successful disable/reboot. Test in Settings with physical mouse. Capture baseline and modified/restored screenshots; check current boot logs and stable PID. If failure, stop and use recovery, do not enable other modules or alter SELinux. ADB-based recovery is only available while device and root respond. Timed restore is best effort, not bootloop protection. Existing Pointify and other Vector modules stay untouched. The script is authored but not yet tested in PowerShell on the actual device; do not claim successful physical validation until operator evidence. It performs no automatic reboot. Scope/CLI output checks may need adjustment to actual Vector output. Do not publish device serial or private logs.

The separate production Enabler is still guarded to emulators. S10 lab confirms physical OEM backend only, not the complete non-Samsung path.

## v0.2 diagnostic checkpoint
Physical S10: Vector 2.2 / API102, system/0, module class loaded in system_server, stock boot stable. No hook or control-ready marker survived Logcat; live capture also empty. v0.2 uses libxposed log() plus Logcat, records lifecycle/resolution markers and errors, retains exact firmware guard and unchanged test hook. PowerShell filters to current system_server PID and requires v0.2 startup markers before Test; Prepare requires verified run ID and disabled old module. Magisk recovery boot only (`adb -s SERIAL reboot recovery`), no automated reboot. Debug APK signing may differ between independent runners; do not force replacement if signature mismatch, disable and safely remove only old lab first. No physical pass claimed.

## v0.3 diagnostic correction
v0.2 installed and booted successfully on physical S10; Vector loaded ProbeModule but its custom tag was absent from retained logs. Verified Vector v2.2 source: `VectorContext.log()` forwards the supplied tag; null selects `VectorContext`, and `daemon/src/main/jni/logcat.cpp` only retains a fixed set of module tags (including VectorContext). v0.3 uses null tag and includes PointifyS10Lab in the message. This corrects the diagnostic transport, not the hook itself. Physical hook remains unverified.
