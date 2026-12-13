"""Guarded start-only Preview Delete Account callable; not registered or deployed."""
from dataclasses import dataclass
import json
import re

from account_erasure import PREVIEW, Rejected
from erasure_identity import VerifiedErasureAuthentication, preview_erasure_verifier
from erasure_store import FirestoreErasureStore

_ACTION = "delete_pointify_account"
_BEARER = re.compile(r"Bearer ([A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+)")
_MAX_BODY = 128
_MAX_AUTH = 8199


@dataclass(frozen=True, slots=True)
class Readiness:
    """Future trusted server inspection only, not client input or default config."""
    exact_preview_scope: bool
    all_writers_fenced: bool
    complete_owner_cleanup_adapters: bool
    independent_absence_and_auth_last: bool

    def permits_intent(self):
        return all(value is True for value in (self.exact_preview_scope, self.all_writers_fenced,
                                               self.complete_owner_cleanup_adapters,
                                               self.independent_absence_and_auth_last))


@dataclass(frozen=True, slots=True)
class Reply:
    status: int
    code: str


def _strict_pairs(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("duplicate confirmation field")
        result[key] = value
    return result


def _valid_confirmation(raw):
    if type(raw) is not bytes or not 1 <= len(raw) <= _MAX_BODY:
        return False
    try:
        value = json.loads(raw.decode("utf-8"), object_pairs_hook=_strict_pairs)
    except (UnicodeError, ValueError, RecursionError):
        return False
    return (type(value) is dict and set(value) == {"action", "confirm"}
            and value["action"] == _ACTION and value["confirm"] is True)


def _handler(verify, operations, inspect_readiness=None):
    """No public UID, operation ID, provider token claims or deployment switch."""
    def delete_account(*, method, authorization, body):
        if method != "POST":
            return Reply(405, "method_not_allowed")
        if not _valid_confirmation(body):
            return Reply(400, "explicit_delete_confirmation_required")
        if inspect_readiness is None:
            return Reply(503, "account_deletion_unavailable")
        token = (_BEARER.fullmatch(authorization) if type(authorization) is str
                 and len(authorization) <= _MAX_AUTH else None)
        if token is None:
            return Reply(403, "reauthentication_required")
        try:
            verified = verify(token[1])
            if type(verified) is not VerifiedErasureAuthentication:
                raise Rejected("unverified account context")
            identity = verified.identity
            if identity.project != PREVIEW or identity.email_verified is not True:
                raise Rejected("wrong account context")
        except Rejected:
            return Reply(403, "reauthentication_required")
        except Exception:
            return Reply(503, "account_deletion_unavailable")
        try:
            readiness = inspect_readiness(verified)
            if type(readiness) is not Readiness or not readiness.permits_intent():
                return Reply(503, "account_deletion_unavailable")
            # #159 binds generation inside its actual begin transaction and
            # #154 derives the internal operation key from the verified UID.
            # Do not serialize that key or advance a cleanup/Auth worker here.
            operations.start_verified(verified, confirm=True)
        except Exception:
            return Reply(503, "account_deletion_unavailable")
        return Reply(202, "deletion_pending")

    return delete_account


def preview_delete_account_function(admin_app, db, *, inspect_readiness=None):
    """Construct the Preview callable without mounting a route or scheduling it.

    With no trusted readiness provider, even valid confirmation is disabled and
    performs no Auth verification or Firestore reads/writes. The default must
    remain until real cleanup and auth-last safeguards can be verified.
    """
    if inspect_readiness is None:
        return _handler(None, None)
    if not callable(inspect_readiness):
        raise Rejected("unverified deployment readiness")
    verify = preview_erasure_verifier(admin_app)
    operations = FirestoreErasureStore(db)
    return _handler(verify, operations, inspect_readiness)
