# Pointify local backup and restore

Settings → Backup & restore creates a versioned `.pointify-backup` file using Android's document picker. This is separate from the existing single-design `.pointify` file and requires neither an account nor app network access. A document provider chosen by the user can sync files independently. The backup file is not encrypted. Its SHA-256 trailer detects corruption, not authenticity.

Included: saved designs and their linked images, known favorites, themes, appearance, and custom colors. Excluded: the active pointer, draft, startup and service settings, installed models, permissions, and device-scoped display fingerprints. Per-design size settings remain portable as before.

Restore first validates the complete file and shows an additive review. At confirmation images are decoded and normalized with the same rules as ordinary pointer import, stored under fresh IDs and removed if staging or the state transaction fails. Existing designs are kept; a design-ID collision creates a separate copy and its favorite follows the copy. Changes join the latest Studio state in one DataStore commit, not a snapshot rewrite. Appearance is an unchecked-by-default separate choice. When selected, current personal colors are kept and backup colors fill available slots. Restoring never applies a native pointer or changes startup behavior.

The v1 codec limits the entire file to 16 MiB, each image to the existing 8 MiB image bound, and each counted list to a maximum of 4,096 entries. A corrupt, truncated, unsupported or oversized backup is rejected. An externally interrupted write may leave an unusable incomplete document, but it does not modify app data. A process kill between image staging and the metadata commit can leave unreferenced files; they are never recognized as restored designs. Normal failures clean staged images.

[#61](https://github.com/alroy214/Pointify/issues/61) cloud work still requires the unified account session from #26/#43 and server-side private ownership, versioned sync, quota/conflict/retention rules, and notifications through #62. No cloud infrastructure, sync, signing, or dynamic private backup link is part of this local implementation.

## Optional restore alerts

Backup and updater notices use the shared Pointify dispatcher but keep separate Android channels and IDs. A restore result is announced inline when the app is visible. If the user turns on background restore alerts, a restore completed while the app is not visible can show one replaceable result notification. This option is off by default, exports never notify, and Android permission is requested only when the user explicitly turns it on. Denied or disabled notifications do not prevent restoring; tapping the notice opens Backup & restore without applying a pointer. No background backup scheduling or cloud sync is enabled.
