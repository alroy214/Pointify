# Portable pointer profiles

Pointify exports individual saved designs as UTF-8 JSON files with the `.pointify` extension. A design file is not an app-state backup.

## Version 1

All fields below are required exactly once. Unknown keys, duplicate keys, malformed UTF-8, extra data after the JSON object, and mismatched JSON types are rejected.

| Key | JSON type and permitted value |
| --- | --- |
| `format` | String: `pointify-profile` |
| `version` | Integer: 1 |
| `name` | String: trimmed, 1–40 UTF-16 code units; disallows control characters, selected bidirectional formatting controls and unpaired surrogates |
| `shape` | String: supported shape enum name (case-sensitive) |
| `fill`, `outline` | Signed 32-bit integer ARGB, alpha must be 255 |
| `size` | Finite number: 16–64 dp |
| `stroke` | Finite number: 0–4 dp |
| `opacity` | Finite number: 0.1–1.0 |
| `x`, `y` | Finite numbers: 0–0.99, including the exact exported float endpoint |
| `image` | Canonical Base64 string (no line wrapping), or JSON null |

Supported shape names: `Arrow`, `ClassicArrow`, `SlimArrow`, `LinkHand`, `TextBeam`, `Dot`, `Diamond`, `Ring`, `Cross`, `Triangle`, `ModernDex`.

Use the opacity field rather than alpha in the vector colors. Numeric strings and fractional integers are not accepted.

## Version 2

Designs with non-default scaling or an explicit external override use version 2. All version 1 fields remain required, plus `defaultScale` (finite 0.25–2.0) and `externalScaleOverride` (same range or null for inheritance). Version 1 files still import with 100% default and inherited external scaling. Older readers may reject version 2 files. Connected display IDs are never exported.

## Image handling

Profiles are limited to 12 MiB. Embedded images must decode to static PNG, WebP or JPEG; at most 8 MiB of encoded data and 4096 pixels per input dimension. The decoder rejects partial images and normalizes to sRGB with a maximum dimension of 512 pixels. Transparent backgrounds are supported, but an image must contain at least one decoded pixel with alpha of 10 or greater. Images are re-encoded to PNG in private storage under generated IDs.

## Import, export and share

The importer validates design fields before storing image data. Each imported design receives a fresh local ID; duplicate names get a numeric suffix. Import does not apply the pointer or overwrite existing designs. Themes, favorites, current display selection, local paths and last native requests are not part of the format.

Use Import design to open the Android file picker. A saved design can be exported, shared through Android's share sheet or removed. Built-in designs cannot be overwritten or removed. Files are not signed or authenticated: validation checks their format and supported values, not their author or provenance.
