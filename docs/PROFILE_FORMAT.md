# Portable pointer profiles

Pointify exports individual saved designs as UTF-8 JSON files with the .pointify extension.

## Version 1

| Key | Meaning |
| --- | --- |
| format | pointify-profile |
| version | 1 |
| name | Profile name (up to 40 characters) |
| shape | Pointer shape enum name |
| fill, outline | Signed 32-bit ARGB colors |
| size, stroke | Size and outline width in dp |
| opacity | 0.1–1.0 |
| x, y | Normalized hotspot coordinates |
| image | Base64-encoded image bytes, or null |

Imports validate the format, version, numeric bounds and image payload. Files are limited to 12 MiB; images are limited to 8 MiB before decoding and normalized into private image storage. An imported profile gets a fresh local ID; duplicate names receive a numeric suffix. App themes, favorites, display settings, local paths and signing data are not included.

Use the system file picker for Import and Export, or Share to send a profile through Android's share sheet. The recipient imports the file into their own library.
