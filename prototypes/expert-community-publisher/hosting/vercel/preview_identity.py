"""Restricted Vercel Preview OIDC exchange and one Firestore connectivity read."""
import re

from pointify_recipe_worker import PreviewFirestore

AUDIENCE = ("//iam.googleapis.com/projects/124314541334/locations/global/"
            "workloadIdentityPools/pointify-vercel-preview/providers/vercel-pointify-preview")
IMPERSONATE = ("https://iamcredentials.googleapis.com/v1/projects/-/serviceAccounts/"
               "pointify-vercel-worker@pointify-community-preview.iam.gserviceaccount.com"
               ":generateAccessToken")
SCOPE = "https://www.googleapis.com/auth/datastore"


def token_supplier(token):
    if type(token) is not str or not re.fullmatch(
            r"[A-Za-z0-9_-]{1,4096}(?:\.[A-Za-z0-9_-]{1,4096}){2}", token):
        raise ValueError("missing Preview runtime identity")
    from google.auth.identity_pool import Credentials, SubjectTokenSupplier
    from google.auth.transport.requests import Request

    class Source(SubjectTokenSupplier):
        def get_subject_token(self, context, request):
            return token

    creds = Credentials(
        audience=AUDIENCE,
        subject_token_type="urn:ietf:params:oauth:token-type:jwt",
        token_url="https://sts.googleapis.com/v1/token",
        service_account_impersonation_url=IMPERSONATE,
        subject_token_supplier=Source(),
        scopes=[SCOPE],
    )
    transport = Request()
    def acquire():
        if not creds.valid:
            creds.refresh(transport)
        return creds.token
    return acquire


def verified_firestore_read(token):
    db = PreviewFirestore(token_supplier(token))
    document = db.path("config/community")
    records = db.request("batchGet", {"documents": [document], "mask": {"fieldPaths": ["enabled"]}})
    return any(row.get("found", {}).get("name") == document for row in records)
