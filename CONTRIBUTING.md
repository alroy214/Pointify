# Contributing to Pointify

Bug reports, compatibility findings and focused improvements are welcome.

## Report an issue

Include the Pointify version and channel, device model, Android and One UI versions, and clear steps to reproduce. For external-display issues, include whether DeX or Samsung Multi Control is active. Remove personal information from screenshots and logs.

## Development policy

- All changes go through focused branches and pull requests.
- No direct main commits, force pushes, bypass or auto-merge.
- Eitan explicitly approves each merge; CI, lint, unit and relevant instrumentation checks must pass.
- Never weaken failed tests to obtain green CI.
- Keep preview changes separate from the main release until review is complete.

## Signing and distribution

Use the established, separate permanent signing certificates for main and Preview. Private keys remain outside Git, and distributed signed APKs must be checked against their expected certificate SHA-256. Do not distribute disposable debug-signed APKs as permanent previews.

See [signing](docs/SIGNING.md), [preview signing](docs/PREVIEW_SIGNING.md) and [verification](docs/VERIFICATION.md).

The project-wide license remains pending owner review. Do not assume public repository visibility grants permission to redistribute or relicense the project.
