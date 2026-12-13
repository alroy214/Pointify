"""Read-only Auth-last staging gate. Firebase Auth deletion is not called."""
from dataclasses import dataclass
from enum import Enum

from account_erasure import Rejected
from joined_terminal_lineage_demo import _manifest_rows, capture_known_scope_manifest


class AuthStatus(str,Enum):
    UID_REUSE_NOT_EXCLUDED="uid_reuse_not_excluded"
    DIFFERENT_ACCOUNT_GENERATION="different_account_generation"
    ABSENCE_IS_NOT_COMPLETION="absence_is_not_completion"
    AUTH_VIEW_UNAVAILABLE="auth_view_unavailable"


@dataclass(frozen=True,slots=True)
class ObservedAuthRecord:
    # Trusted internal lookup, never JSON, owner input or an Auth delete receipt.
    uid:str
    creation_ms:int


class VerifiedLookupNotFound(Exception):
    """Boundary sentinel for typed SDK user-not-found only, not arbitrary lookup failure."""


def review_auth_last_readiness(worker,lease,*,lookup_demo_only):
    """Classify a disposable observation; a matching UID/generation is not permission."""
    if not callable(lookup_demo_only):
        raise Rejected("independent Auth lookup unavailable")
    known=capture_known_scope_manifest(worker,lease)
    # Disjoint synthetic identity boundary. No Firebase mutation credential
    # or client token is accepted by this fixture. All outcomes remain blocked.
    try:
        observed=lookup_demo_only(lease.owner_uid)
    except VerifiedLookupNotFound:
        status=AuthStatus.ABSENCE_IS_NOT_COMPLETION
    except Exception:
        status=AuthStatus.AUTH_VIEW_UNAVAILABLE
    else:
        if (type(observed) is not ObservedAuthRecord or observed.uid!=lease.owner_uid
                or type(observed.creation_ms) is not int or observed.creation_ms<=0):
            status=AuthStatus.AUTH_VIEW_UNAVAILABLE
        elif observed.creation_ms!=known.generation:
            status=AuthStatus.DIFFERENT_ACCOUNT_GENERATION
        else:
            status=AuthStatus.UID_REUSE_NOT_EXCLUDED
    # Reject an observation whose Firestore scope/versions shift while the
    # other service is consulted. This read bracket is NOT an Auth transaction.
    if not worker._fence(lease):
        raise Rejected("verification fence changed")
    def recheck(tx):
        worker.expert._bound(tx,lease)
        return _manifest_rows(worker.db,tx,known.key,known.generation),[]
    if worker.db.transact(recheck,read_only=True)!=known.versions:
        raise Rejected("known scope changed while checking Auth")
    return status
