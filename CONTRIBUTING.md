# Development policy
All changes via focused branches and pull requests. No direct main commits. Protected main, no force pushes, no bypass, no auto-merge. Eitan explicitly approves each merge; CI, lint, unit and relevant instrumentation checks must pass. Required checks configured after initial CI run. No official release until approved main passes checks. Never weaken failed tests to obtain green CI.

Permanent signing: create a dedicated private key outside Git, configure CI secrets, pin the public certificate SHA-256 and verify every distributed APK. No disposable APK distribution. Project license and release publication require review.
