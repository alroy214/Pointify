"""Statusless Preview Firestore wake adapter; no credentials, network or deployment."""
from dataclasses import dataclass
from hashlib import sha256
import re

SOURCE = "//firestore.googleapis.com/projects/pointify-community-preview/databases/(default)"
WRITTEN = "google.cloud.firestore.document.v1.written"
GITHUB_WORKFLOW = "community-gallery-hourly.yml"
GITHUB_REF = "main"
UID = r"[A-Za-z0-9_-]{1,128}"
EXPERT = r"[a-f0-9]{64}"
ERASURE = r"(?:[a-f0-9]{64}|[A-F0-9]{64})"
SUBJECT = re.compile(
    r"documents/(?:"
    rf"designs/{UID}_(?:10|[1-9])"
    rf"|expertV2PublicMedia/{EXPERT}"
    rf"|(?:communityVectorAccountVisibility|communityVectorOwnerVisibility|"
    rf"communityAccountErasureAccountGenerations)/{UID}"
    rf"|communityAccountVisibility/{EXPERT}"
    rf"|(?:communityAccountErasureOperations|communityAccountErasureOwnerFences)/{ERASURE}"
    r")"
)
EVENT_ID = re.compile(r"[A-Za-z0-9_.:/=-]{1,256}")


@dataclass(frozen=True)
class GalleryWake:
    # Retain only within the private wake ledger, never in GitHub payloads.
    duplicate_key: str

    def dispatch_arguments(self):
        """Only a fixed wake; the receiver must recompute from current Firestore."""
        return GITHUB_WORKFLOW, {"ref": GITHUB_REF}


def parse_authenticated_firestore_event(event):
    """Call only after provider event authentication; this is not authentication.

    Validate only the event envelope, discard its data, retain no transition or
    source revision to replay, and exclude all projection output paths.
    """
    if type(event) is not dict or event.get("specversion") != "1.0" or event.get("source") != SOURCE:
        return None
    subject, event_id = event.get("subject"), event.get("id")
    if (event.get("type") != WRITTEN or type(subject) is not str or type(event_id) is not str
            or not SUBJECT.fullmatch(subject) or not EVENT_ID.fullmatch(event_id)):
        return None
    stable = sha256(("pointify-preview-gallery-wake-v1\n" + SOURCE + "\n" + event_id).encode("ascii")).hexdigest()
    return GalleryWake(stable)
