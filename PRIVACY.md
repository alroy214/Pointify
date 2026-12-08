# Privacy

The current Pointify native studio stores designs, favorites, active profile identity, appearance, display size preferences and imported images locally. It does not use analytics, tracking, input capture, Accessibility, overlays, root or broad storage access. An optional user-initiated update check requests public release metadata from GitHub over HTTPS. GitHub receives ordinary connection metadata, such as an IP address; Pointify does not send designs, prompts, accounts or device identifiers. No background polling or automatic downloads or installs.

Android's file picker grants access to user-selected files. Imported images are validated, normalized to PNG and stored in private app storage. Portable design files are checked against an exact schema and are not authenticated. Export writes a user-selected profile to a chosen destination. Share uses a scoped, temporary read-only URI for the selected profile via Android's share sheet. The app does not upload files itself.

Removing a design does not automatically delete images shared by other designs. Clearing app storage removes local data.

Apply sends the rendered bitmap and hotspot to Android's native pointer interface. The app stores the last submitted request locally. Restore clears that request. A temporary Preview does not persist its candidate; it requests restoration of the preceding Pointify pointer or system default. Factory reset clears local app data, including saved designs and imported images, but not files exported elsewhere. The optional Remouse on boot setting uses RECEIVE_BOOT_COMPLETED to reapply it after startup and is off by default. There is no persistent background service.

Optional online community features ([#26](https://github.com/alroy214/Pointify/issues/26)) and a separately distributed privileged add-on ([#27](https://github.com/alroy214/Pointify/issues/27)) are planned separately. Neither is included in the current Android app. Any future online feature requires explicit participation and a separate privacy review; local studio functions must remain independent of accounts and connectivity.
