"""Composition of real Render Preview visibility dependencies from reviewed inputs."""
from dataclasses import dataclass
import re
from threading import Lock
from typing import Callable

from preview_visibility_startup import ReviewedVisibilityStartup

_KEY = re.compile(r"[a-f0-9]{64}")
_MAX_VERSION_CODE = (1 << 31) - 1
_POLICY = ("config", "expertRecipeQueue")


@dataclass(frozen=True, slots=True)
class ReviewedRenderVisibilityInputs:
    """Operator-reviewed deployment evidence, never inferred from client input or environment.

    The two attribution callbacks must validate real evidence in the given
    transaction for the same policy version and audited public-read/writer
    scope across both providers. The owner callback additionally proves that
    the specific verified owner is wholly covered. Missing/expired evidence
    remains unavailable, not a partially hidden account.
    """
    firestore_oauth_token: Callable[[], str]
    firebase_lookup_authority: object
    signed_preview_cert_sha256: str
    signed_preview_version_code: int
    expert_policy_update_time: str
    proof_limits: object
    trusted_https: Callable
    prove_attribution_scope: Callable
    prove_owner_attribution: Callable
    prove_receipt_storage_ready: Callable
    reviewed_hidden_ids: frozenset[str] = frozenset()
    report_status: Callable = lambda _: None


_RENDER_ACCOUNT = "pointify-render-worker@pointify-community-preview.iam.gserviceaccount.com"


def reviewed_render_lookup_authority(explicit_credential):
    """Use the already provisioned service identity; do not discover one or mint a key."""
    from google.auth.transport.requests import Request
    from google.oauth2.service_account import Credentials
    from preview_visibility_firebase_rest import IDENTITY_TOOLKIT_SCOPE, PreviewIdentityToolkitAuthority
    from account_visibility_transport import PROJECT

    if (type(explicit_credential) is not Credentials
            or explicit_credential.service_account_email != _RENDER_ACCOUNT
            or explicit_credential.project_id != PROJECT):
        return None
    scoped = explicit_credential.with_scopes((IDENTITY_TOOLKIT_SCOPE,))
    transport = Request()
    lock = Lock()

    def obtain():
        with lock:
            if not scoped.valid:
                scoped.refresh(transport)
            return scoped.token

    return PreviewIdentityToolkitAuthority(PROJECT, IDENTITY_TOOLKIT_SCOPE, obtain)


_RENDER_SERVICE = "srv-dcdmtdnlot8c73926ue0"
_RENDER_HOST = "pointify-expert-preview-backup.onrender.com"


def reviewed_free_render_https_ingress(*, service_id, free_web_service_verified):
    """End-to-edge TLS for the exact reviewed free Preview public service.

    Render redirects public HTTP to HTTPS, terminates TLS at its edge, and
    does not allow Free web services to receive private-network requests.
    Review the installed service/plan before configuring; never accept any
    X-Forwarded-* input as authentication or as TLS evidence.
    """
    import os

    if service_id != _RENDER_SERVICE or free_web_service_verified is not True:
        return None

    def trusted(environ):
        return (os.getenv("RENDER") == "true"
                and os.getenv("RENDER_SERVICE_ID") == _RENDER_SERVICE
                and os.getenv("GOOGLE_CLOUD_PROJECT") == "pointify-community-preview"
                and environ.get("HTTP_HOST") == _RENDER_HOST)

    return trusted


def verify_preview_publication_inventory(db, tx, *, reviewed_provider_scope, reviewed_hidden_ids, note=lambda _: None):
    """Validate a bounded, exact snapshot; never infer owners of hidden legacy rows.

    reviewed_provider_scope is independent proof that all active public readers
    use account visibility, and that only attributed writers can publish. It is
    not a flag supplied by callers or replaced by an empty feed. Query only
    metadata, with no media bytes or personal account data in the result.
    """
    from hashlib import sha256
    from firestore_server import FirestoreError, decode_fields, encode

    def select(collection, limit, fields, **options):
        return {"structuredQuery": {"from": [{"collectionId": collection}],
                 "limit": limit, "select": {"fields": [{"fieldPath": f} for f in fields]},
                 **options}, "transaction": tx}

    def rows(body, collection, maximum):
        data = db.request("POST", ":runQuery", body)
        if type(data) is not list or not data:
            raise ValueError("no inventory response")
        result = {}
        for item in data:
            if type(item) is not dict:
                raise ValueError("invalid inventory response")
            if "error" in item:
                error = item["error"]
                if type(error) is dict and error.get("status") == "PERMISSION_DENIED":
                    raise FirestoreError("PERMISSION_DENIED")
                raise FirestoreError("STREAM_ERROR")
            if "document" not in item:
                if "readTime" not in item:
                    raise ValueError("incomplete inventory response")
                continue
            document = item["document"]
            name = document["name"].rsplit("/", 1)[-1]
            if name in result or document["name"] != db.path((collection, name)):
                raise ValueError("unexpected inventory path")
            result[name] = decode_fields(document.get("fields", {}))
            if len(result) > maximum:
                raise ValueError("inventory exceeded its verified scope")
        return result

    if (type(reviewed_hidden_ids) is not frozenset or len(reviewed_hidden_ids) > 20
            or any(type(x) is not str or not _KEY.fullmatch(x) for x in reviewed_hidden_ids)
            or not callable(reviewed_provider_scope)):
        return False
    phase = "provider_scope"
    try:
        if reviewed_provider_scope(db, tx) is not True:
            return False
        phase = "feed_index"
        name = db.path(("expertV2PublicFeed", "recent"))
        feed, = db.request("POST", ":batchGet", {"documents":[name], "transaction":tx,
                                                "mask":{"fieldPaths":["ids"]}})
        if feed.get("missing") == name and "found" not in feed:
            ids = []
        else:
            found = feed["found"]
            if found["name"] != name or "missing" in feed:
                return False
            # Match the public gateway: an index without an ids field does
            # not publish anything. Still require the full media census below.
            ids = decode_fields(found.get("fields", {})).get("ids", [])
        if (type(ids) is not list or len(ids) > 20
                or any(type(x) is not str or not _KEY.fullmatch(x) for x in ids)
                or len(set(ids)) != len(ids)):
            return False
        phase = "media_index"
        media = "expertV2PublicMedia"
        inventory = rows(select(media, 81, ("status", "ownerKey")), media, 80)
        if not set(ids) <= inventory.keys():
            return False
        observed_hidden = set()
        for identifier, row in inventory.items():
            if not _KEY.fullmatch(identifier):
                return False
            state, owner = row.get("status"), row.get("ownerKey")
            if state == "hidden" and "ownerKey" not in row:
                if identifier not in reviewed_hidden_ids or identifier in ids:
                    return False
                observed_hidden.add(identifier)
                continue
            if state not in ("published", "withdrawn") or type(owner) is not str or not _KEY.fullmatch(owner):
                return False
            if state == "withdrawn" and identifier in ids:
                return False
            phase = "job_index"
            jobs = "expertV2TrustedJobs"
            matches = rows(select(jobs, 2, ("owner", "publicationId", "status", "publicationWithdrawn"),
                where={"fieldFilter":{"field":{"fieldPath":"publicationId"}, "op":"EQUAL",
                                      "value":encode(identifier)}}), jobs, 1)
            key, job = next(iter(matches.items()))
            if (not re.fullmatch(r"[a-f0-9]{64}-[a-f0-9]{64}", key)
                    or key.partition("-")[0] != owner or sha256(key.encode()).hexdigest() != identifier
                    or job.get("publicationId") != identifier or job.get("owner") != owner
                    or job.get("status") != "published"
                    or (state == "withdrawn" and job.get("publicationWithdrawn") is not True)
                    or (state == "published" and "publicationWithdrawn" in job)):
                return False
        return observed_hidden == reviewed_hidden_ids
    except FirestoreError as error:
        outcome = "read_denied" if error.code == "PERMISSION_DENIED" else "read_failed"
        note("inventory_" + phase + "_" + outcome)
        return False
    except (RuntimeError, OSError, ValueError, TypeError, KeyError, StopIteration, AttributeError):
        note("inventory_" + phase + "_not_proven")
        return False


def reviewed_preview_receipt_storage(*, reviewed_commit):
    """Verify the service can commit and read its own reserved receipt probe.

    One fixed non-user document, outside challenge/ticket identifier space.
    Existing private receipt rules deny clients. Unconfigured or stale source
    cannot mutate storage. This proves the actual worker database grants, not
    a successful health check. The normal receipt lifecycle is independent.
    """
    import os
    from threading import Lock
    from time import monotonic
    from preview_native_visibility_function import LIVE_RECEIPTS, _right_transport

    if type(reviewed_commit) is not str or not re.fullmatch(r"[a-f0-9]{40}", reviewed_commit):
        return None
    path = (LIVE_RECEIPTS, "operator-storage-probe-v1")
    value = {"kind":"operator-storage-probe-v1", "deployment":reviewed_commit}
    lock = Lock()
    last_ok = {}

    def ready(db):
        if (os.getenv("RENDER") != "true" or os.getenv("RENDER_SERVICE_ID") != _RENDER_SERVICE
                or os.getenv("GOOGLE_CLOUD_PROJECT") != "pointify-community-preview"
                or os.getenv("RENDER_GIT_COMMIT") != reviewed_commit
                or not _right_transport(db, False)):
            return False
        with lock:
            if last_ok.get("db") is db and monotonic() < last_ok["until"]:
                return True
            try:
                def commit(tx):
                    old, = db.read(tx, path)
                    if old is not None and (old.fields.get("kind") != value["kind"]
                            or set(old.fields) != set(value)):
                        return False, []
                    return True, [db.write(path, value, exists=False if old is None else None,
                                           version=None if old is None else old.version)]

                def confirm(tx):
                    doc, = db.read(tx, path)
                    return doc is not None and doc.fields == value, []

                if db.transact(commit) is not True or db.transact(confirm, read_only=True) is not True:
                    return False
                last_ok.update(db=db, until=monotonic() + 600)
                return True
            except (RuntimeError, OSError, ValueError, TypeError, KeyError):
                return False

    return ready


def build_reviewed_render_visibility(inputs=None):
    if type(inputs) is not ReviewedRenderVisibilityInputs:
        return None
    from account_visibility_transport import PROJECT
    from firestore_server import Firestore, STAMP
    from preview_visibility_firebase_rest import IDENTITY_TOOLKIT_SCOPE, PreviewIdentityToolkitAuthority
    from preview_visibility_host import PreviewVisibilityDependencies
    from preview_visibility_spark_policy import SparkProofLimits, SparkVisibilityProofPolicy

    authority = inputs.firebase_lookup_authority
    limits = inputs.proof_limits
    if (type(authority) is not PreviewIdentityToolkitAuthority or authority.project != PROJECT
            or authority.scope != IDENTITY_TOOLKIT_SCOPE or not callable(authority.access_token)
            or type(limits) is not SparkProofLimits or not limits.valid()
            or type(inputs.signed_preview_cert_sha256) is not str
            or not _KEY.fullmatch(inputs.signed_preview_cert_sha256)
            or type(inputs.signed_preview_version_code) is not int
            or not 1 <= inputs.signed_preview_version_code <= _MAX_VERSION_CODE
            or type(inputs.expert_policy_update_time) is not str
            or not STAMP.fullmatch(inputs.expert_policy_update_time)
            or not all(map(callable, (inputs.firestore_oauth_token, inputs.trusted_https,
                                      inputs.prove_attribution_scope, inputs.prove_owner_attribution,
                                      inputs.prove_receipt_storage_ready)))):
        return None

    def approved_scope(db, tx):
        try:
            policy, = db.read(tx, _POLICY, mask=["requireAttributedPublicMedia"])
        except KeyError as error:
            if error.args != ("fields",):
                raise
            return False
        return (policy is not None and policy.version == inputs.expert_policy_update_time
                and policy.fields.get("requireAttributedPublicMedia") is True
                and inputs.prove_attribution_scope(db, tx) is True)

    def owner_is_covered(db, tx, uid):
        return approved_scope(db, tx) and inputs.prove_owner_attribution(db, tx, uid) is True

    def prepare(pid):
        db = Firestore(PROJECT, oauth_token=inputs.firestore_oauth_token)
        admission = SparkVisibilityProofPolicy(db, enabled=True, limits=limits)
        return PreviewVisibilityDependencies(
            db=db,
            approved_signing_digests=(inputs.signed_preview_cert_sha256,),
            approved_version_codes=(inputs.signed_preview_version_code,),
            firebase_admin_app=None,
            trusted_https=inputs.trusted_https,
            admit_proof=admission.admit,
            prove_attribution=owner_is_covered,
            prove_receipt_storage_ready=inputs.prove_receipt_storage_ready,
            worker_pid=pid,
            single_worker=True,
            preload=False,
            enabled=True,
            firebase_lookup_authority=authority,
        )

    def verify_ready(deps):
        if type(deps) is not PreviewVisibilityDependencies or deps.firebase_lookup_authority is not authority:
            return False
        if inputs.prove_receipt_storage_ready(deps.db) is not True:
            inputs.report_status("receipt_gate_rejected")
            return False
        inputs.report_status("receipt_gate_passed")
        def proved_inventory(tx):
            ready = verify_preview_publication_inventory(
                deps.db, tx, reviewed_provider_scope=approved_scope,
                reviewed_hidden_ids=inputs.reviewed_hidden_ids, note=inputs.report_status)
            return ready, []

        safe = deps.db.transact(proved_inventory, read_only=True) is True
        inputs.report_status("inventory_passed" if safe else "inventory_gate_rejected")
        return safe

    return ReviewedVisibilityStartup(prepare_dependencies=prepare, verify_readiness=verify_ready)


_VERIFIED_RULES = "07a33d85579bdd14cf08cdaffecd49c6233c283b30fdac9768f602b0637e7c1b"
_VERIFIED_VERCEL = "dpl_BYVGp8pGULJDc3jdGd9s6m3NFQz6"
_FIRESTORE_SCOPE = "https://www.googleapis.com/auth/datastore"


# This is the last reviewed Render Preview deployment that actually mounted
# the route. Its non-time approval data can be reused only by explicit opt-in
# on its replacement deployment; its expired timestamp grants nothing alone.
_DURABLE_PLAN_PREDECESSOR = "b8dede448f5c760ee75accd939356b22ff8bad3c"
_DURABLE_APPROVAL = "POINTIFY_RENDER_VISIBILITY_DURABLE"


def _approved_plan_mode(plan_commit, valid_until, running_commit, durable_value, now):
    if durable_value == "1":
        if (plan_commit == running_commit and valid_until is None) or (
                plan_commit == _DURABLE_PLAN_PREDECESSOR and running_commit != plan_commit
                and type(valid_until) is int and valid_until > 0):
            return "durable"
        return None
    if durable_value in ("", "0") and plan_commit == running_commit and (
            type(valid_until) is int and now < valid_until <= now + 172800):
        return "finite"
    return None


def compose_render_preview_from_approved_plan(env, note):
    """Connect the real provider dependencies when the exact Preview operator opts in."""
    import json
    import os
    from time import time

    commit = env.get("RENDER_GIT_COMMIT", "")
    if (env is not os.environ or env.get("POINTIFY_RENDER_NATIVE_VISIBILITY") != "1"
            or env.get("RENDER") != "true" or env.get("RENDER_SERVICE_ID") != _RENDER_SERVICE
            or env.get("GOOGLE_CLOUD_PROJECT") != "pointify-community-preview"
            or not isinstance(commit, str) or not re.fullmatch(r"[a-f0-9]{40}", commit)
            or env.get("POINTIFY_RENDER_VISIBILITY_COMMIT") != commit
            or env.get("FIRESTORE_EMULATOR_HOST") or env.get("FIREBASE_AUTH_EMULATOR_HOST")):
        return None

    def unique(pairs):
        out = {}
        for key, value in pairs:
            if key in out:
                raise ValueError("duplicate activation setting")
            out[key] = value
        return out

    def fail(phase):
        note(phase)
        return None

    try:
        raw = env.get("POINTIFY_RENDER_VISIBILITY_PLAN", "")
        if not isinstance(raw, str) or not 1 <= len(raw) <= 4000:
            return fail("plan_missing")
        plan = json.loads(raw, object_pairs_hook=unique)
        if (type(plan) is not dict or set(plan) != {"rules", "vercel", "free", "validUntil", "cert", "version",
                                                  "legacyHiddenIds", "renderCommit"}
                or plan["rules"] != _VERIFIED_RULES or plan["vercel"] != _VERIFIED_VERCEL
                or plan["free"] is not True
                or type(plan["cert"]) is not str or not _KEY.fullmatch(plan["cert"])
                or type(plan["version"]) is not int or not 1 <= plan["version"] <= _MAX_VERSION_CODE
                or type(plan["legacyHiddenIds"]) is not list or len(plan["legacyHiddenIds"]) > 20
                or any(type(x) is not str or not _KEY.fullmatch(x) for x in plan["legacyHiddenIds"])
                or len(set(plan["legacyHiddenIds"])) != len(plan["legacyHiddenIds"])):
            return fail("plan_invalid")
        mode = _approved_plan_mode(plan["renderCommit"], plan["validUntil"], commit,
                                   env.get(_DURABLE_APPROVAL, ""), time())
        if mode is None:
            return fail("plan_inactive")
    except (TypeError, ValueError, KeyError):
        return fail("plan_invalid")

    from account_visibility_transport import PROJECT
    from firestore_server import Firestore
    from google.auth import default
    from google.auth.transport.requests import Request
    from preview_visibility_spark_policy import SparkProofLimits

    try:
        creds, project = default(scopes=(_FIRESTORE_SCOPE,))
        auth_lookup = reviewed_render_lookup_authority(creds)
        if project != PROJECT or auth_lookup is None:
            return fail("firebase_identity_unverified")
        refresh_lock = Lock()
        request = Request()
        def firestore_token():
            with refresh_lock:
                if not creds.valid:
                    creds.refresh(request)
                return creds.token
        db = Firestore(PROJECT, oauth_token=firestore_token)

        def policy_read(tx):
            policy, = db.read(tx, _POLICY, mask=["requireAttributedPublicMedia"])
            if policy is None or policy.fields.get("requireAttributedPublicMedia") is not True:
                return None, []
            return policy.version, []
        policy_version = db.transact(policy_read, read_only=True)
        if policy_version is None:
            return fail("attribution_policy_not_ready")
    except Exception:
        return fail("firebase_policy_lookup_failed")

    def reviewed_scope(store, tx):
        # This independent record comes only from the authorized Preview deploy
        # configuration. The builder separately pins and revalidates Firestore
        # policy in this transaction and checks the full bounded startup census.
        return (store.url == db.url and isinstance(tx, str) and bool(tx)
                and env.get("RENDER_GIT_COMMIT") == commit
                and env.get("POINTIFY_RENDER_VISIBILITY_COMMIT") == commit
                and env.get("POINTIFY_RENDER_NATIVE_VISIBILITY") == "1"
                and env.get("POINTIFY_RENDER_VISIBILITY_PLAN") == raw
                and mode == _approved_plan_mode(plan["renderCommit"], plan["validUntil"], commit,
                                                env.get(_DURABLE_APPROVAL, ""), time()))

    def reviewed_owner(store, tx, uid):
        # Legacy coverage was checked before mounting; new trusted publications
        # are always attributed. The transition itself also independently
        # validates the owner's complete vector inventory before any mutation.
        return (reviewed_scope(store, tx) and type(uid) is str
                and bool(re.fullmatch(r"[A-Za-z0-9_-]{1,128}", uid)))

    ready_storage = reviewed_preview_receipt_storage(reviewed_commit=commit)
    def prove_storage(store):
        good = ready_storage(store)
        if not good:
            note("receipt_storage_unavailable")
        return good
    ready = build_reviewed_render_visibility(ReviewedRenderVisibilityInputs(
        firestore_oauth_token=firestore_token, firebase_lookup_authority=auth_lookup,
        signed_preview_cert_sha256=plan["cert"], signed_preview_version_code=plan["version"],
        expert_policy_update_time=policy_version, proof_limits=SparkProofLimits(300, 12, 90, 20, 600),
        trusted_https=reviewed_free_render_https_ingress(service_id=_RENDER_SERVICE, free_web_service_verified=True),
        prove_attribution_scope=reviewed_scope, prove_owner_attribution=reviewed_owner,
        prove_receipt_storage_ready=prove_storage, reviewed_hidden_ids=frozenset(plan["legacyHiddenIds"]),
        report_status=note))
    if ready is None:
        return fail("activation_inputs_invalid")
    return ready
