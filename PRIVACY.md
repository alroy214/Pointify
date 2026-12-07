# Privacy

Pointify stores designs, favorites, active profile identity, appearance, display size preferences and imported images locally. It does not use internet permission, analytics, tracking, input capture, Accessibility, overlays, root or broad storage access.

Android's file picker grants access to user-selected files. Imported images are validated and stored in private app storage. Export writes a user-selected profile to a chosen destination. Share uses a scoped, temporary read-only URI for the selected profile via Android's share sheet. The app does not upload files itself.

Removing a design does not automatically delete images shared by other designs. Clearing app storage removes local data.

Apply sends the rendered bitmap and hotspot to Android's native pointer interface. The app stores the last submitted request locally. Restore clears that request. The optional Remouse on boot setting uses RECEIVE_BOOT_COMPLETED to reapply it after startup and is off by default. There is no persistent background service.
