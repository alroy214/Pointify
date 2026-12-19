# Parallel Preview operation wake and wait

The trusted broker must create an opaque operation for each exact approved
publish, hide, delete or restore, before the canonical mutation completes.
The phone initiates it; it must not be able to mint trusted receipts or mark
them ready. Existing clients do not yet write this contract. The broker
must commit the ready transition with the final canonical/public change:
only after completed verified assets for publish/restore, or confirmed
hidden/deleted state for hide/delete. An older operation must be superseded
before its later completion can be accepted. No late publish may resurrect
a newer hide or delete.

The inactive Preview listener sends an early opaque operation wake, and
another only for exact requested-to-ready on the same action/generation.
GitHub sees only the opaque operation ID and fixed main workflow/ref. The
read-only workflow job waits on one exact Firestore document for at most
40 seconds; if already ready it returns immediately. Superseded, aborted,
invalid, unavailable or timed-out operations never reach publication. This
is a bounded loop inside one invoked job, not a standing poll or scheduler.

The operation job cannot fall through to the legacy publisher even if
ready. A future publisher must verify the exact new receipt and latest
canonical visibility immediately before accepted output, then follow the
reviewed PR/retirement protocol. No billing, IAM, credentials, existing
host, app, publisher, cron, or live settings changed. The bridge, exact
wait, and canonical writer require separate commissioning; keep all off
until the broker, composed Rules, and real lifecycle are verified.
