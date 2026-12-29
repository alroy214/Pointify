"""Unmounted Preview report-wake coordinator; no live entry point or secrets.

Only a successful, already committed native Regular report is admissible.
Before live use, verify both fixed ledger collections are server-only, agree
on retention/erasure and pin the existing private bot scope. The dedupe HMAC
key must stay stable; rotate only with data migration. No polling or replay of
ambiguous creation. The caller supplies only a design ID and Firebase bearer.
The injected verifier is existing preview_claims; the transport must use the
Reports App (not the gallery App), bound HTTPS, no redirect, bounded responses,
and never log bearer, credential, private issue body or report data.
"""

import hashlib
import hmac
import re
import threading
from datetime import datetime, timedelta

from firestore_server import Timestamp
from report_notification_contract import (
    DeliveryState, installation_request, issue_payload,
    valid_created_issue, valid_installation_scope,
)

PROJECT = "pointify-community-preview"
PREFIX = f"projects/{PROJECT}/databases/(default)/documents"
SEGMENT = re.compile(r"[A-Za-z0-9_.-]{1,200}")
TOKEN = re.compile(r"ghs_[A-Za-z0-9_.-]{16,4092}")
REASONS = frozenset({"spam", "abuse", "copyright", "unsafe_design", "other"})
NOTICE_COLLECTION = "reportModerationNoticesV1"
RATE_COLLECTION = "reportModerationRateV1"
MAX_PER_MINUTE = 10
MAX_REPORT_AGE = timedelta(days=1)
MAX_INFLIGHT = 8
MAX_INGRESS_BODY_BYTES = 512


class LocalIngressGate:
    """Bound simultaneous attempts, including rejected requests, in one process.

    Not a distributed quota: a mounted handler MUST enforce raw body/rate/abuse
    limits at trusted ingress before decoding requests or validating tokens.
    """
    def __init__(self):
        self._slots = threading.BoundedSemaphore(MAX_INFLIGHT)

    def acquire(self, raw_body_size):
        return (type(raw_body_size) is int and 0 < raw_body_size <= MAX_INGRESS_BODY_BYTES
                and self._slots.acquire(blocking=False))

    def release(self):
        self._slots.release()


LOCAL_INGRESS_GATE = LocalIngressGate()


def _safe_segment(value):
    return type(value) is str and value not in (".", "..") and bool(SEGMENT.fullmatch(value))


def _uid_from_claims(authorization, verify):
    if (type(authorization) is not str or not authorization.isascii()
            or not 8 <= len(authorization) <= 8192 or not authorization.startswith("Bearer ")):
        return None
    token = authorization[7:]
    if not token or any(c.isspace() for c in token):
        return None
    try:
        claims = verify(token)
    except Exception:
        return None
    if (type(claims) is not dict or claims.get("iss") != "https://securetoken.google.com/" + PROJECT
            or claims.get("aud") != PROJECT or claims.get("email_verified") is not True
            or not _safe_segment(claims.get("sub"))):
        return None
    return claims["sub"]


def _opaque(key, domain, *values):
    wire = "\x00".join(("pointify-report-notice-v1", domain, *values)).encode("ascii")
    return hmac.new(key, wire, hashlib.sha256).hexdigest()


def _recent(value, now):
    if not isinstance(value, Timestamp):
        return False
    try:
        created = datetime.fromisoformat(value.value.replace("Z", "+00:00"))
        return created.tzinfo is not None and now - MAX_REPORT_AGE <= created <= now + timedelta(seconds=30)
    except (AttributeError, ValueError, TypeError, OverflowError):
        return False


def _valid_receipt(db, tx, uid, design_id, now):
    """Full report read: projection cannot prove absence of unexpected fields.

    Native Firestore rules must also enforce createdAt == request.time; this
    service verifies freshness but cannot distinguish an unchecked client timestamp.
    """
    if not db.native_writer_open(tx, uid):
        return False
    parent, = db.read(tx, ("designs", design_id), mask=["ownerUid", "status"], require_complete=True)
    report, = db.read(tx, ("designs", design_id, "reports", uid),
                      require_complete=True)
    if parent is None or report is None or not report.version:
        return False
    owner = parent.fields.get("ownerUid")
    fields = report.fields
    if (not _safe_segment(owner) or owner == uid or parent.fields.get("status") != "published"
            or set(fields) != {"actorUid", "reason", "details", "createdAt"}
            or fields["actorUid"] != uid or type(fields["reason"]) is not str
            or fields["reason"] not in REASONS or fields["details"] != ""
            or not _recent(fields["createdAt"], now)):
        return False
    return True


def _preflight(db, key, uid, design_id, now):
    if (getattr(db, "prefix", None) != PREFIX or type(key) is not bytes or len(key) < 32
            or not _safe_segment(uid) or not _safe_segment(design_id)):
        return "rejected"
    notice = (NOTICE_COLLECTION, _opaque(key, "report", uid, design_id))
    def transaction(tx):
        if not _valid_receipt(db, tx, uid, design_id, now):
            return "rejected", []
        existing, = db.read(tx, notice, require_complete=True)
        return ("already_reserved" if existing is not None else "eligible"), []
    return db.transact(transaction)


def _reserve(db, key, uid, design_id, now):
    if (getattr(db, "prefix", None) != PREFIX or type(key) is not bytes or len(key) < 32
            or not _safe_segment(uid) or not _safe_segment(design_id)):
        return "rejected", None
    notice = (NOTICE_COLLECTION, _opaque(key, "report", uid, design_id))
    rate = (RATE_COLLECTION, _opaque(key, "rate", uid))
    reference = _opaque(key, "reference", uid, design_id)[:32]
    minute = int(now.timestamp()) // 60

    def transaction(tx):
        # Reservation commit is the authorization linearization point. If
        # report deletion or erasure wins first, this transaction must fail.
        # If reservation wins, external delivery can be in flight; no Firestore
        # transaction can atomically retract a third-party HTTP operation.
        if not _valid_receipt(db, tx, uid, design_id, now):
            return ("rejected", None), []
        existing, bucket = db.read(tx, notice, rate, require_complete=True)
        if existing is not None:
            return ("already_reserved", None), []
        count = 0
        if bucket is not None:
            stored = bucket.fields
            if (set(stored) != {"minute", "count"} or type(stored["minute"]) is not int
                    or type(stored["count"]) is not int or not 1 <= stored["count"] <= MAX_PER_MINUTE
                    or stored["minute"] > minute or not bucket.version):
                return ("waiting", None), []
            if stored["minute"] == minute:
                count = stored["count"]
        if count >= MAX_PER_MINUTE:
            return ("rate_limited", None), []
        # One pseudonymous logical notice per actor/design path; a later native
        # .set of the same document cannot authorize an additional issue.
        notice_row = {"reference": reference, "state": DeliveryState.RESERVED.value}
        bucket_row = {"minute": minute, "count": count + 1}
        return ("reserved", (notice, reference)), [
            db.write(notice, notice_row, exists=False),
            db.write(rate, bucket_row, exists=False) if bucket is None
            else db.write(rate, bucket_row, version=bucket.version),
        ]

    return db.transact(transaction)


def _finish(db, path, reference, outcome):
    def transaction(tx):
        existing, = db.read(tx, path, require_complete=True)
        expected = {"reference": reference, "state": DeliveryState.RESERVED.value}
        if existing is None or existing.fields != expected or not existing.version:
            return False, []
        return True, [db.write(path, {"reference": reference, "state": outcome.value},
                               version=existing.version)]
    return db.transact(transaction)


def ingest_committed_report(authorization, design_id, *, db, dedupe_key, scope,
                            verify_claims, acquire_token, post_issue, clock,
                            raw_body_size, ingress_gate=LOCAL_INGRESS_GATE):
    """Unmounted; no network transmission on rejected, duplicate or uncertain reservations.

    A trusted handler must calculate the actual bounded raw byte count. The
    local gate limits concurrency for all valid-size attempts, including invalid
    authentication, but is not a durable cross-instance request quota.
    """
    if not ingress_gate.acquire(raw_body_size):
        return "rate_limited"
    try:
        uid = _uid_from_claims(authorization, verify_claims)
        if uid is None or not _safe_segment(design_id):
            return "rejected"
        try:
            now = clock()
            if not isinstance(now, datetime) or now.tzinfo is None or now.utcoffset() != timedelta(0):
                return "waiting"
            status = _preflight(db, dedupe_key, uid, design_id, now)
            if status != "eligible":
                return status
            installation = acquire_token(scope.installation_id, installation_request(scope))
            if not valid_installation_scope(installation, scope):
                return "waiting"
            token = installation.get("token")
            if type(token) is not str or not TOKEN.fullmatch(token):
                return "waiting"
            # Repeat fresh receipt and erasure checks after token acquisition.
            now = clock()
            if not isinstance(now, datetime) or now.tzinfo is None or now.utcoffset() != timedelta(0):
                return "waiting"
            state, reservation = _reserve(db, dedupe_key, uid, design_id, now)
        except Exception:
            # No send on ambiguous reservation ACK. Configuration errors before
            # reservation leave a known unconsumed logical notice.
            return "waiting"
        if state != "reserved" or reservation is None:
            return state
        path, reference = reservation
        outcome = DeliveryState.UNKNOWN
        try:
            response = post_issue(scope.issues_url, token, issue_payload(scope, reference, DeliveryState.RESERVED))
            if valid_created_issue(response, scope, reference):
                outcome = DeliveryState.DELIVERED
        except Exception:
            # Unknown outbound outcome: never retry creation.
            pass
        try:
            if not _finish(db, path, reference, outcome):
                return "waiting"
        except Exception:
            return "waiting"
        return "delivered" if outcome is DeliveryState.DELIVERED else "waiting"
    finally:
        ingress_gate.release()
