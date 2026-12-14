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
            return False
        return deps.db.transact(lambda tx: (approved_scope(deps.db, tx), []), read_only=True) is True

    return ReviewedVisibilityStartup(prepare_dependencies=prepare, verify_readiness=verify_ready)
