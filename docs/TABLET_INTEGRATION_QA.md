# Single tablet Preview validation

This draft combines the local backup and shared notification changes from #94,
current editor/AI Designer and Quick Settings work from #82, the hardened DeX
service and Glass navigation from #89, and the manual inline updater from #78.
It is not a Stable release and does not enable a new live Community feature.

1. Editor: apply a design, edit and save it, and check that Undo/Redo survives.
   Check the labeled image share/download actions and the compact AI dialog.
   Use Design edits the draft; it must not apply the native pointer.
2. DeX: follow the separate hardware acceptance in DEX_SCALING.md. The generic
   emulator cannot certify Samsung display handoff or resize.
3. Updates: switch Preview to Stable during a request and verify the old result
   cannot replace the new source's result. Keep the #78 manual three-channel UI;
   opening it disables legacy scheduled update notices, not restore alerts.
4. Local backup: export a disposable design, edit it, then restore. Expect a
   separate restored copy and no pointer change. Optional restore alerts only
   occur when enabled and the app is not visible.
5. Community publishing changes and experimental animated/raster cursor work
   are outside this hardware candidate until independently ready.
