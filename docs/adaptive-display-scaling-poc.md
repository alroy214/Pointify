# Adaptive display scaling (experimental #13)

## Current behavior

Pointify identifies connected displays and uses the saved override for the
display that contains the app when you Apply or Preview. An unknown or ambiguous
display uses the design's default or external scale. None of these choices are
gated by a device model or firmware.

Background tracking of the system pointer is a separate feature. Pointify tries
the platform's named pointer-display capability first. An older device-specific
read is retained only where that fallback was verified; unavailable readers
must not be guessed. This is not a claim that background handoff works on
every device.

## Historical experiment

The original result came from one test tablet. It verified the read path, not
physical handoff using the native setter and reader together.

The persisted adaptiveScalingEnabled preference defaults to true on the supported device. The last successful applied request is the durable desired design. When the Activity is resumed, or an enabled reapply-on-boot completes, start one sticky foreground service only if display candidates need different rendered pixel sizes. Stop on disconnect, equal sizes, disable, or restore. Cache by pixel size. Preview/Apply/Restore share the existing request lock; preview rollback invalidates the service's last applied size. No DUMP, accessibility, root, wake lock or input capture.

Known limitations: a DisplayListener cannot wake a dead process; after the last external display is removed, reconnect while the app is dead is not solved. START_STICKY is not a guarantee against force-stop or user stop. Android presentation flags are candidates, not proof of separate physical displays. The 33 ms interval is provisional. This original prototype did not yet include display identity or persisted per-monitor overrides; the current Apply/Preview behavior is described above. No change to Base Size rendering. Validate actual external display switching, preview and restore races, disconnect, restart, notification, resource use and reconnect on hardware before merging.

## Follow-up prototype

Connection receiver listens for observed HDMI and USB connection broadcasts and logs delivery and start results. Delivery to a dead modern app and permission to start a foreground service are independent, unproven requirements. Test with am kill, not force-stop. HDMI is not a documented implicit broadcast exemption. No background job or permanent service is introduced as a workaround.

Version 1 fingerprints hash the app-scoped Android ID, built-in/external role, display name, available product metadata and supported physical resolutions. No raw Android ID is stored. Display IDs are runtime-only. Concurrent duplicate fingerprints are excluded from persistent matching. Different monitors with identical metadata connected separately may still match. Connected-display overrides are stored in StudioState; absent or ambiguous keys use the profile's generic scale. Account sync and backup export/import are not present in this branch and must explicitly serialize displayScaleOverrides in their own implementation. Do not treat the hashed identifiers as anonymous. Update privacy disclosure before shipping cloud backup.
