"""Default-off composition of the existing Preview report transaction and bot."""
from datetime import datetime, timezone
from pathlib import Path
import re
from threading import Lock
from time import monotonic

from firestore_server import Firestore
from preview_mount import PROJECT, preview_claims
from report_notification_contract import PrivateModerationScope
from report_private_transport import PrivateReportTransport
from report_submission_mount import FLAG, make_report_adapter

RUNTIME = {
    "RENDER": "true",
    "RENDER_SERVICE_ID": "srv-dcdmtdnlot8c73926ue0",
    "RENDER_EXTERNAL_URL": "https://pointify-expert-preview-backup.onrender.com",
}
ATTESTED = "POINTIFY_RENDER_REPORT_ACTIVATION_ATTESTED_V1"
NATIVE_ONLY = "POINTIFY_RENDER_REPORT_NATIVE_ONLY_V1"
REPORTS_KEY = Path("/etc/secrets/pointify-reports.pem")
HMAC_KEY = Path("/etc/secrets/pointify-reports-hmac")
REQUIRED = ("POINTIFY_REPORTS_APP_ID", "POINTIFY_REPORTS_INSTALLATION_ID",
            "POINTIFY_REPORTS_REPOSITORY_ID", "POINTIFY_REPORTS_OWNER",
            "POINTIFY_REPORTS_REPOSITORY")
# Local only: strict single-worker admission budget before parsing or auth.
# The operator must prove infrastructure/proxy and distributed bounds before
# ATTESTED is enabled; this process-local budget alone is not that proof.
LOCAL_PER_MINUTE = 12


class LocalAdmission:
    def __init__(self, clock=monotonic):
        self._clock = clock
        self._lock = Lock()
        self._minute = None
        self._used = 0

    def __call__(self):
        now = int(self._clock()//60)
        with self._lock:
            if self._minute is None or now > self._minute:
                self._minute, self._used = now, 0
            if now < self._minute or self._used >= LOCAL_PER_MINUTE:
                return False
            self._used += 1
            return True


def _read_bounded(path, cap):
    with path.open("rb") as f:
        result = f.read(cap+1)
    if not 0 < len(result) <= cap:
        raise ValueError("bounded secret required")
    return result


def _number(value):
    if type(value) is not str or not re.fullmatch(r"[1-9][0-9]{0,15}", value):
        raise ValueError("protected numeric App configuration required")
    return int(value)


def configured_report_route(env, oauth_token, *, preview_enabled=False,
                            db_factory=Firestore, claims=preview_claims, read_secret=_read_bounded,
                            make_transport=PrivateReportTransport, local_admission_factory=LocalAdmission):
    """Only activate after an independently authorized runtime/proxy gate.

    All source defaults are off. No credentials or database construction while
    dormant. ATTESTED must remain absent until actual deployed proxy/framing,
    worker/instance bounds, native integration and secret scope are reviewed.
    No Firebase transaction or App installation token is acquired pre-auth.
    """
    if (preview_enabled is not True or env.get(FLAG) != "1"
            or env.get("POINTIFY_V2_PUBLICATION_API") != "1"
            or env.get("GOOGLE_CLOUD_PROJECT") != PROJECT
            or any(env.get(k) != v for k,v in RUNTIME.items())
            or any(env.get(k) for k in ("FIRESTORE_EMULATOR_HOST", "FIREBASE_AUTH_EMULATOR_HOST"))
            or env.get(ATTESTED) != "1" or env.get(NATIVE_ONLY) != "1"):
        return None

    def dependencies():
        values = [env.get(k) for k in REQUIRED]
        app, installation, repo = map(_number, values[:3])
        scope = PrivateModerationScope(installation, repo, values[3], values[4])
        # Distinct Reports App credentials only. No fallback to Gallery key.
        raw = read_secret(HMAC_KEY, 65)
        if not re.fullmatch(rb"[a-f0-9]{64}\n?", raw):
            raise ValueError("stable 256-bit HMAC secret required")
        key = bytes.fromhex(raw.decode("ascii").strip())
        transport = make_transport(app, scope, lambda: read_secret(REPORTS_KEY, 8192))
        db = db_factory(PROJECT, oauth_token=oauth_token)
        return dict(db=db, key=key, scope=scope, verify_claims=claims,
                    acquire_token=transport.acquire_token, post_issue=transport.post_issue,
                    read_issue=transport.read_issue, reconcile_issue=transport.reconcile_issue,
                    clock=lambda: datetime.now(timezone.utc))

    try:
        return make_report_adapter(env, activation_attested=True, legacy_ingest_active=False,
                    dependency_factory=dependencies, admission=local_admission_factory())
    except Exception:
        # A misconfigured deployment stays unavailable; never fall back to
        # direct delivery or log configuration, credentials, or report data.
        return None
