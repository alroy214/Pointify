# Existing trusted Expert publish confirmation (#334)

The only existing explicit, public-authorized Expert action found is the
verified POST to `/v2/community/expert/jobs/{job}/publish`. Its ready job
and private reviewed media exist already: renderer output is not a
publication instruction. The pre-render client slot request is draft/review
work, not consent to publish. Do not emit a publish intent from it.

This default-off, primary Preview-only handoff validates the existing
explicit owner confirmation, current ready reviewed PNG, scope/visibility,
quota, exact original bytes/digest, and owner generation and erasure/fence
conditions. It creates an opaque **requested** record and private binding
in one transaction. Then the canonical publication action and GitHub
wait can proceed independently: the existing gateway rechecks owner,
ready job, review, current visibility and exact bound receipt in a
fresh transaction. That transaction conditionally commits the canonical
public media, its publication time, and **ready** on the exact operation
with an update-time precondition. Nothing except an opaque operation ID
is passed to GitHub. Existing GIF and disabled/backup behavior are
unchanged. No secret or writer permission is added to the phone.

If final approval/state changes, the operation is not marked ready. A
current reader must still verify latest source and scope before external
output. Existing idempotent publication returns do not regenerate a
receipt; uncompleted operations safely defer under the bounded waiter.

Not implemented here: a real explicit simultaneous pre-render publish
control with consent, Android native direct hide/restore/delete intent
creation or atomic receipt cancellation, author browser/native creator
inventory publication, completed canonical GitHub output/asset retirement,
Functions/Rules activation. Existing Android and erasure flows cannot be
secretly interpreted as expert hosted confirmations. No production,
Render, IAM, credential, billing, rollout, or live action is made.
