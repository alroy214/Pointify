"""Private per-item Expert visibility verification; not a library revision or delivery receipt."""
from datetime import datetime, timezone
from hashlib import sha256
import re

from firebase_library_source_snapshot import PREFIX
from firestore_server import STAMP, Timestamp, native_erasure_operation_path
from publication_gateway import ID, UID, _expert_visibility_receipt_path


class ReceiptUnavailable(ValueError):
    pass


def _valid_time(value):
    return type(value) is str and bool(STAMP.fullmatch(value))


def _int_generation(value):
    return type(value) is int and 0 < value < 253402300800000


def read_current_expert_visibility_receipt(db, wake):
    if getattr(db, "prefix", None) != PREFIX or type(wake) is not str or not re.fullmatch(ID, wake):
        raise ReceiptUnavailable()

    def observe(tx):
        (row,) = db.read(tx, _expert_visibility_receipt_path(wake), require_complete=True)
        data = row.fields if row else {}
        if (set(data) != {"schema", "publication", "trustedJob", "accountGeneration",
                         "provider", "generation", "trustedJobVersion", "previousMediaVersion",
                         "previous", "next", "operation"}
                or type(data["schema"]) is not int or data["schema"] != 2
                or not _valid_time(row.version) or not _valid_time(data["trustedJobVersion"])
                or not _valid_time(data["previousMediaVersion"]) or not _int_generation(data["accountGeneration"])):
            raise ReceiptUnavailable()
        previous, target, op = data["previous"], data["next"], data["operation"]
        if (previous, target, op) not in (("visible", "hidden", "hide"), ("hidden", "visible", "republish")):
            raise ReceiptUnavailable()
        publication, job = data["publication"], data["trustedJob"]
        if (type(publication) is not str or not re.fullmatch(ID, publication)
                or type(job) is not str or not re.fullmatch(ID + "-" + ID, job)
                or sha256(job.encode("ascii")).hexdigest() != publication
                or type(data["generation"]) is not int or (data["provider"], data["generation"])
                not in (("primary", 1), ("backup", 1), ("backup", 2))):
            raise ReceiptUnavailable()
        owner = job.split("-", 1)[0]
        trusted, review, media = db.read(
            tx, ("expertV2TrustedJobs", job), ("expertV2PrivateReviews", job),
            ("expertV2PublicMedia", publication), require_complete=True,
            mask=["owner", "ownerUid", "ownerKey", "status", "publicationId", "publicationWithdrawn", "provider",
                  "generation", "reviewSha256", "sha256", "publishedAt", "publicationVisibility"],
        )
        uid = review.fields.get("ownerUid") if review else None
        if type(uid) is not str or not UID.fullmatch(uid) or sha256(uid.encode("ascii")).hexdigest() != owner:
            raise ReceiptUnavailable()
        if trusted is None or media is None or trusted.version != data["trustedJobVersion"] or media.version != row.version:
            # Never accept the same visible state again after another transition, erasure or an external edit.
            # If the backend does not report equal updateTimes for the original atomic writes, fail closed.
            raise ReceiptUnavailable()
        state, item = trusted.fields, media.fields
        digit = state.get("reviewSha256")
        if (state.get("owner") != owner or state.get("status") != "published"
                or state.get("publicationId") != publication or state.get("publicationWithdrawn") is True
                or state.get("provider") != data["provider"] or type(state.get("generation")) is not int
                or state.get("generation") != data["generation"] or item.get("ownerKey") != owner
                or item.get("status") != "published" or item.get("publicationVisibility") != target
                or type(digit) is not str or not re.fullmatch(ID, digit) or item.get("sha256") != digit):
            raise ReceiptUnavailable()
        operations, key = native_erasure_operation_path(uid)
        community, expert, generation, profile, vector, direct, owner_state, *blocked = db.read(
            tx, ("config", "community"), ("config", "expertRecipeQueue"),
            ("communityAccountErasureAccountGenerations", uid), ("profiles", uid),
            ("communityVectorAccountVisibility", uid), ("communityVectorOwnerVisibility", uid),
            ("communityAccountVisibility", owner), (operations, key), (operations, key.upper()),
            ("communityAccountErasureOwnerFences", key), ("communityAccountErasureOwnerFences", key.upper()),
            mask=["enabled", "publicReadEnabled", "individualVisibilityEnabled", "createdAtMs", "state"],
            require_complete=True,
        )
        if (not community or community.fields.get("enabled") is not True
                or community.fields.get("publicReadEnabled") is not True
                or not expert or expert.fields.get("enabled") is not True
                or expert.fields.get("individualVisibilityEnabled") is not True or profile is None
                or not generation or not _int_generation(generation.fields.get("createdAtMs"))
                or generation.fields["createdAtMs"] != data["accountGeneration"]
                or any(row is not None for row in blocked)
                or any(row is not None and row.fields.get("state") != "visible" for row in (vector, direct, owner_state))):
            raise ReceiptUnavailable()
        origin = item.get("publishedAt")
        if type(origin) is not Timestamp or not _valid_time(origin.value):
            raise ReceiptUnavailable()
        start = datetime.fromisoformat(origin.value.replace("Z", "+00:00"))
        delta = start - datetime(1970, 1, 1, tzinfo=timezone.utc)
        if (delta.days * 86400 + delta.seconds) * 1000 + delta.microseconds // 1000 < data["accountGeneration"]:
            raise ReceiptUnavailable()
        return {"schema": 1, "wake": wake, "operation": op}, []

    return db.transact(observe, read_only=True)


RECEIPT_ROUTE = "/api/expert/v2/gallery/expert-visibility-receipt/"


def make_event_visibility_receipt_reader(db_factory, jwks, *, enabled=False, actor_id=None):
    """Review-only builder. Mounting or enabling it is a separate deployment decision."""
    from regular_gallery_github_library import verify_library_event_writer
    from regular_gallery_github_read import _reply

    def app(env, start):
        path = env.get("PATH_INFO", "")
        if enabled is not True or type(path) is not str or not path.startswith(RECEIPT_ROUTE):
            return _reply(start, "404 Not Found", {"status": "not_found"})
        if (env.get("REQUEST_METHOD") != "GET" or env.get("QUERY_STRING", "")
                or env.get("CONTENT_LENGTH", "") not in ("", "0") or env.get("HTTP_TRANSFER_ENCODING")
                or env.get("HTTP_CONTENT_ENCODING")):
            return _reply(start, "400 Bad Request", {"status": "invalid_request"})
        if not verify_library_event_writer(env.get("HTTP_AUTHORIZATION"), jwks, trusted_app_actor_id=actor_id):
            return _reply(start, "403 Forbidden", {"status": "forbidden"})
        wake = path[len(RECEIPT_ROUTE):]
        if not re.fullmatch(ID, wake):
            return _reply(start, "404 Not Found", {"status": "not_found"})
        try:
            proof = read_current_expert_visibility_receipt(db_factory(), wake)
        except ReceiptUnavailable:
            return _reply(start, "404 Not Found", {"status": "not_found"})
        except Exception:
            return _reply(start, "503 Service Unavailable", {"status": "unavailable"})
        return _reply(start, "200 OK", proof)

    return app
