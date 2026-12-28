"""Preview-only unmounted synchronous report submission and recovery.

No route, credential reader, or HTTP transport is installed here. This is an
alternative to the legacy post-commit ingest module, not an additional sender.
Only a trusted native handler calls this after bounding raw bytes and verifying
transport/auth and global ingress controls. The existing Render service must
use the independently scoped private Reports App, never the Gallery App.
No unattended delivery promise: PREPARED may require an explicit recovery.
SENDING and UNKNOWN never authorize another issue creation.
"""
from datetime import datetime, timedelta
import re

from firestore_server import Timestamp, native_erasure_operation_path
from report_notification_contract import (
    DeliveryState, installation_request, issue_payload,
    valid_created_issue, valid_installation_scope,
)
from report_notification_delivery import (
    LOCAL_INGRESS_GATE, PREFIX, REASONS, TOKEN, NOTICE_COLLECTION, RATE_COLLECTION,
    _opaque, _recent, _safe_segment, _uid_from_claims,
)

ACTOR = re.compile(r"[A-Za-z0-9_-]{1,128}")
LIMIT_ACTOR = 5
LIMIT_GLOBAL = 30
PREPARED, SENDING, DELIVERED, UNKNOWN = "prepared", "sending", "delivered", "unknown"
SCHEMA = 2


def _actor(value):
    return type(value) is str and ACTOR.fullmatch(value) is not None


def _now(clock):
    value = clock()
    if not isinstance(value, datetime) or value.utcoffset() != timedelta(0):
        raise ValueError("UTC server clock required")
    return value


def _hold_open(member, now):
    if member is None:
        return True
    hold = member.fields.get("accountDeletionHold", False)
    if hold is False:
        return True
    if not isinstance(hold, Timestamp):
        return False
    try:
        value = datetime.fromisoformat(hold.value.replace("Z", "+00:00"))
        return value.tzinfo is not None and value <= now
    except (AttributeError, TypeError, ValueError, OverflowError):
        return False


def _erasure_open(db, tx, uid):
    path = native_erasure_operation_path(uid)
    upper = (path[0], path[1].upper())
    paths = (path,) if upper == path else (path, upper)
    return all(row is None for row in db.read(tx, *paths, require_complete=True))


def _admissible(db, tx, uid, design_id, now):
    """Mirror deployed Rules; owner distinct and no legacy actorless write."""
    config, member, parent = db.read(tx, ("config", "community"), ("members", uid),
        ("designs", design_id), require_complete=True)
    if (config is None or config.fields.get("enabled") is not True
            or config.fields.get("writesEnabled") is not True or parent is None
            or parent.fields.get("status") != "published" or not _hold_open(member, now)):
        return False
    owner = parent.fields.get("ownerUid")
    return _actor(owner) and owner != uid and _erasure_open(db, tx, uid) and _erasure_open(db, tx, owner)


def _paths(key, uid, design_id):
    return (("designs", design_id, "reports", uid),
            (NOTICE_COLLECTION, _opaque(key, "report", uid, design_id)),
            _opaque(key, "reference", uid, design_id)[:32])


def _bucket(db, path, row, minute, limit):
    count = 0
    if row is not None:
        d = row.fields
        if (set(d) != {"minute", "count"} or type(d["minute"]) is not int
                or type(d["count"]) is not int or not 1 <= d["count"] <= limit
                or d["minute"] > minute or not row.version):
            raise ValueError("malformed limit")
        if minute == d["minute"]:
            count = d["count"]
    if count >= limit:
        return None
    values = {"minute": minute, "count": count + 1}
    return (db.write(path, values, exists=False) if row is None
            else db.write(path, values, version=row.version))


def _admit_attempt(db, key, uid, now):
    """Count all shaped authenticated attempts before any bot token request."""
    minute = int(now.timestamp()) // 60
    actor_path = (RATE_COLLECTION, _opaque(key, "submit-rate", uid))
    global_path = (RATE_COLLECTION, _opaque(key, "submit-global"))
    def transaction(tx):
        actor, shared = db.read(tx, actor_path, global_path, require_complete=True)
        a = _bucket(db, actor_path, actor, minute, LIMIT_ACTOR)
        g = _bucket(db, global_path, shared, minute, LIMIT_GLOBAL)
        return (False, []) if a is None or g is None else (True, [a, g])
    return db.transact(transaction)


def _create_at_server_time(db, path, fields):
    """Firestore v1 Write: creation CAS and commit-time field transform."""
    wire = db.write(path, fields, exists=False)
    if (wire.get("currentDocument") != {"exists": False}
            or set(wire) != {"update", "currentDocument"}):
        raise ValueError("exact creation write required")
    wire["updateTransforms"] = [{"fieldPath": "createdAt", "setToServerValue": "REQUEST_TIME"}]
    return wire


def _receipt(report, ledger, uid, reason, reference, now):
    if report is None or ledger is None or not report.version or not ledger.version:
        return False
    data, notice = report.fields, ledger.fields
    return (set(data) == {"actorUid", "reason", "details", "createdAt"}
            and data["actorUid"] == uid and data["reason"] == reason and data["details"] == ""
            and set(notice) == {"schema", "reference", "state", "createdAt"}
            and type(notice["schema"]) is int and notice["schema"] == SCHEMA
            and notice["reference"] == reference and notice["state"] in
                (PREPARED, SENDING, DELIVERED, UNKNOWN)
            and data["createdAt"] == notice["createdAt"] and _recent(data["createdAt"], now))


def _prepare(db, key, uid, design_id, reason, action, now):
    report_path, ledger_path, reference = _paths(key, uid, design_id)
    def transaction(tx):
        if not _admissible(db, tx, uid, design_id, now):
            return "rejected", []
        report, ledger = db.read(tx, report_path, ledger_path, require_complete=True)
        if report is None and ledger is None:
            if action != "submit":
                return "missing", []
            # Both transforms use REQUEST_TIME from the same commit; receipt is
            # tied to the canonical row, not merely the actor/design lookup.
            return "new", [
                _create_at_server_time(db, report_path,
                    {"actorUid": uid, "reason": reason, "details": ""}),
                _create_at_server_time(db, ledger_path,
                    {"schema": SCHEMA, "reference": reference, "state": PREPARED}),
            ]
        if report is not None and ledger is None:
            # Direct legacy native write: do not retrofit an owner notification.
            return "existing_untracked", []
        if not _receipt(report, ledger, uid, reason, reference, now):
            return "waiting", []
        return ledger.fields["state"], []
    return db.transact(transaction)


def _transition(db, key, uid, design_id, reason, now, expected, target):
    report_path, ledger_path, reference = _paths(key, uid, design_id)
    def transaction(tx):
        if not _admissible(db, tx, uid, design_id, now):
            return False, []
        report, ledger = db.read(tx, report_path, ledger_path, require_complete=True)
        if not _receipt(report, ledger, uid, reason, reference, now) or ledger.fields["state"] not in expected:
            return False, []
        return True, [db.write(ledger_path, {**ledger.fields, "state": target}, version=ledger.version)]
    return db.transact(transaction)


def submit_report(authorization, design_id, reason, action, *, db, key, scope,
                  verify_claims, acquire_token, post_issue, read_issue, reconcile_issue,
                  clock, raw_body_size, ingress_gate=LOCAL_INGRESS_GATE):
    """Inert contract: action submit or explicit recover; no implicit retry.

    Returns generic internal status only, never lookup data, UID, reference,
    issue URL, or reason. The native UI must distinguish saved from notification
    confirmed; completed means exact private issue readback + durable finish.
    read_issue must GET the exact private issue URL from a valid POST response.
    Reconcile injection must search the exact private reference via bounded
    authenticated transport; only complete unique matches can mark delivered.
    A confirmed assigned GitHub issue is not proof an email was delivered.
    """
    if not ingress_gate.acquire(raw_body_size):
        return "rate_limited"
    try:
        uid = _uid_from_claims(authorization, verify_claims)
        if (not _actor(uid) or not _safe_segment(design_id) or type(reason) is not str
                or reason not in REASONS or action not in ("submit", "recover")
                or getattr(db, "prefix", None) != PREFIX or type(key) is not bytes or len(key) < 32):
            return "rejected"
        try:
            if not _admit_attempt(db, key, uid, _now(clock)):
                return "rate_limited"
            state = _prepare(db, key, uid, design_id, reason, action, _now(clock))
        except Exception:
            # A lost creation/attempt commit ACK is not proof it failed.
            return "waiting"
        if state == DELIVERED:
            return "completed"
        if state == PREPARED and action != "recover":
            return "saved_pending"
        if state in (SENDING, UNKNOWN) and action != "recover":
            return "waiting"
        if state not in ("new", PREPARED, SENDING, UNKNOWN):
            return state
        reference = _paths(key, uid, design_id)[2]
        try:
            installation = acquire_token(scope.installation_id, installation_request(scope))
            if not valid_installation_scope(installation, scope):
                return "saved_pending" if state in ("new", PREPARED) else "waiting"
            token = installation.get("token")
            if type(token) is not str or not TOKEN.fullmatch(token):
                return "saved_pending" if state in ("new", PREPARED) else "waiting"
        except Exception:
            return "saved_pending" if state in ("new", PREPARED) else "waiting"
        if state in (SENDING, UNKNOWN):
            # Positive exact readback only; zero/unknown/duplicates never authorize POST.
            try:
                result = reconcile_issue(scope.issues_url, token, reference)
                if (type(result) is dict and result.get("complete") is True
                        and type(result.get("matches")) is list and len(result["matches"]) == 1
                        and valid_created_issue(result["matches"][0], scope, reference)
                        and _transition(db, key, uid, design_id, reason, _now(clock),
                            (SENDING, UNKNOWN), DELIVERED)):
                    return "completed"
            except Exception:
                pass
            return "waiting"
        try:
            # Last transactional admission: PREPARED->SENDING is the precise
            # irreversible send authorization. Erasure/delete winning first
            # blocks it. If SENDING wins, later erasure cannot retract HTTP.
            if not _transition(db, key, uid, design_id, reason, _now(clock), (PREPARED,), SENDING):
                return "waiting"
        except Exception:
            return "waiting"  # Ambiguous SENDING ACK => do not POST.
        outcome = UNKNOWN
        try:
            result = post_issue(scope.issues_url, token, issue_payload(scope, reference, DeliveryState.RESERVED))
            if valid_created_issue(result, scope, reference):
                # A POST response is not independent positive readback. The
                # trusted transport must GET this exact private issue URL, no
                # redirects or retry of issue creation.
                number = result["number"]
                observed = read_issue(f"{scope.issues_url}/{number}", token)
                if valid_created_issue(observed, scope, reference) and observed["number"] == number:
                    outcome = DELIVERED
        except Exception:
            pass
        try:
            if _transition(db, key, uid, design_id, reason, _now(clock), (SENDING,), outcome):
                return "completed" if outcome == DELIVERED else "waiting"
        except Exception:
            pass
        return "waiting"
    finally:
        ingress_gate.release()
