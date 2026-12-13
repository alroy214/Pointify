# Roadmap

Pointify’s stable release is a local Android pointer studio: design a cursor, save it to your library, and apply or restore the actual system pointer on compatible Samsung devices. See the [latest stable release](https://github.com/alroy214/Pointify/releases/latest) and the [compatibility guide](../README.md#compatibility) before installing.

## Tablet Preview: what is in testing

[Pointify #95](https://github.com/alroy214/Pointify/pull/95) brings the editor, DeX behavior, Community, backup, and update flows into one tablet Preview. It is a separate app from Stable.

| Area | What the Preview includes |
| :--- | :--- |
| Studio | Navigation that preserves the requested section, a local GIF import and trial, and Basic AI design suggestions. Basic prefers Gemini Nano when available and offers an embedded free-text fallback without a second download. |
| Expert | An optional model-pack download for local PNG/GIF generation on supported ARM64 devices. Community publication uses a separate server-rendered review flow, not a direct upload from the user’s photo library. |
| Community | Guest browsing, account sign-in, publishing eligible pointer designs, and one reversible star per verified account and design, including the author’s own design. |
| Profile portability | Local backup and restore, plus account-scoped cloud backup under test in Firebase Preview. |
| Updates | A direct-distribution update flow under test. Stable, Main Preview and PR Preview have distinct distribution roles; see [Downloads](../README.md#downloads). |

The [integration CI](https://github.com/alroy214/Pointify/actions/runs/49058402870) passed across four Android emulator API levels. Guest browsing and verified email sign-in were also exercised against Preview on an x86_64 emulator. This does not establish system-pointer support or Expert rendering on x86_64, nor is it proof of a signed tablet release.

### What remains before release

- Verify the signed #95 build on Samsung tablet hardware: native Apply and Restore, click targeting, DeX and external-display transitions, and keeping touch, pen and mouse input unchanged.
- Exercise Basic with and without Nano, and verify the Expert model download, local PNG/GIF generation, and native GIF trial on supported ARM64 hardware.
- Run the live Preview flows end to end: account backup and restore, Expert publication from private review through guest playback, and Vercel-to-Render failover. Preview service availability is not evidence of successful publication.
- Verify a signed in-place update preserves local designs. Follow the [verification checklist](VERIFICATION.md) for recording results.

## Separate experiments and future work

- [Independent per-display pointer sizing](https://github.com/alroy214/Pointify/issues/13): [#126](https://github.com/alroy214/Pointify/pull/126) is a separate native-cache investigation, not part of #95 and not a per-display sizing fix.
- Explore additional OEM paths and [optional companion integrations](https://github.com/alroy214/Pointify/issues/27) where supported, without requiring them for the local studio.
- Continue localization, accessibility and package-size improvements, and grow the curated pointer collection.

See [open issues](https://github.com/alroy214/Pointify/issues) for individual development tasks.
