from datetime import datetime, timedelta, timezone
from email.message import Message
from hashlib import sha256
from io import BytesIO
import json
import os
from pathlib import Path
import unittest
from unittest.mock import patch
from uuid import uuid4

from firestore_claim import EmulatorFirestore
from firestore_server import Timestamp, decode_fields, fields
from pointify_recipe_worker import WORKER_PATH, make_wsgi
from pointify_sprite_renderer import PointifySpriteRenderer
from protected_primary import ProtectedPrimary
from publication_gateway import make_publication_wsgi
from trusted_dispatch import make_dispatch_wsgi

KEY = "test-only-worker-secret-" * 2
AUTOMATION = "test-only-automation-secret-" * 2


@unittest.skipUnless(os.getenv("POINTIFY_V2_EMULATOR_PORT") and os.getenv("POINTIFY_SPRITE_ASSETS") and os.getenv("POINTIFY_SPRITE_NATIVE"),
                     "isolated Firestore and pinned native model required")
class BridgeNativeTest(unittest.TestCase):
    def test_bound_primary_timeout_then_same_receipt_backup_review_and_publication(self):
        port = int(os.environ["POINTIFY_V2_EMULATOR_PORT"])
        db = EmulatorFirestore(port, "demo-" + uuid4().hex)
        assets = Path(os.environ["POINTIFY_SPRITE_ASSETS"])
        engine = PointifySpriteRenderer(assets, Path(os.environ["POINTIFY_SPRITE_NATIVE"]))
        vocab = json.loads((assets / "vocab.json").read_text())
        uid = "local-verified-owner"
        now = datetime(2026, 12, 11, 0, 2, tzinfo=timezone.utc)
        created = "2026-12-11T00:00:00Z"
        job = sha256(f"1:{created}".encode()).hexdigest()
        owner = sha256(uid.encode()).hexdigest()
        recipe = dict(version=2, model=1, tokenIds=[vocab["red"], vocab["dragon"]] + [0] * 10,
                      seed=42, format=1, motion=1, hotX=9, hotY=9)
        paths = ("config/community", "config/expertRecipeQueue",
                 f"expertRecipeRequests/{uid}/slots/1")
        records = ({"enabled": True, "writesEnabled": True, "publicReadEnabled": True},
                   {"enabled": True, "pilotUids": [uid], "requireAttributedPublicMedia": True},
                   {"ownerUid": uid, "createdAt": Timestamp(created), "recipe": recipe})
        db.request("commit", {"writes": [{"update": {"name": db.path(k), "fields": fields(v)}}
                                          for k, v in zip(paths, records)]})

        def verify(token):
            return {"uid": uid, "email_verified": token == "local-verified"}

        worker = make_wsgi(db, engine, KEY, clock=lambda: now)
        requests = []
        class FakeVercelHTTPS:
            def __init__(self, host, *, timeout):
                if host != "test-preview.vercel.app" or timeout != 40:
                    raise AssertionError("expected configured Preview only")
            def request(self, method, path, *, body, headers):
                if method != "POST" or path != "/api/expert":
                    raise AssertionError("expected raw worker only")
                if headers["x-vercel-protection-bypass"] != AUTOMATION:
                    raise AssertionError("expected a server-only provider auth header")
                requests.append(json.loads(body))
                # Model Vercel's protected hop stripping only the provider header.
                env = {"PATH_INFO":WORKER_PATH,"REQUEST_METHOD":"POST","CONTENT_TYPE":headers["Content-Type"],
                       "CONTENT_LENGTH":str(len(body)),"HTTP_AUTHORIZATION":headers["Authorization"],
                       "pointify.host_role":"primary","wsgi.input":BytesIO(body)}
                statuses = []
                data = b"".join(worker(env, lambda status, response_headers: statuses.append(int(status.split()[0]))))
                self.payload = BytesIO(data)
                self.status = statuses[0]
                self.headers = Message()
                self.headers["Content-Type"] = "application/json"
            def getresponse(self):
                return self
            def read(self, n):
                return self.payload.read(n)
            def close(self):
                pass

        relay = ProtectedPrimary("https://test-preview.vercel.app", AUTOMATION, KEY, connection=FakeVercelHTTPS)
        ingress = make_dispatch_wsgi(db, verify, worker, role="backup", dispatcher_key=KEY,
                                    primary_bridge=relay, clock=lambda: now)
        gateway = make_publication_wsgi(db, verify, clock=lambda: now)
        def http(app, tail, method="GET", token=None, payload=None):
            data = b"" if payload is None else json.dumps(payload).encode()
            env = {"PATH_INFO":"/v2/community/expert/"+tail,"REQUEST_METHOD":method,
                   "CONTENT_TYPE":"application/json","wsgi.input":BytesIO(data)}
            if payload is not None:
                env["CONTENT_LENGTH"] = str(len(data))
            if token is not None:
                env["HTTP_AUTHORIZATION"] = "Bearer " + token
            statuses = []
            wire = b"".join(app(env, lambda status, headers: statuses.append(int(status.split()[0]))))
            return statuses[0], wire
        def dispatch():
            status, body = http(ingress, "slots/1/dispatch", "POST", "local-verified")
            return status, json.loads(body)

        with patch("pointify_recipe_worker.render_recipe_v2", side_effect=TimeoutError):
            self.assertEqual(dispatch(), (202, {"jobId":job,"status":"rendering"}))
        self.assertEqual(dispatch(), (202, {"jobId":job,"status":"rendering"}))
        now += timedelta(minutes=3)
        self.assertEqual(dispatch(), (200, {"jobId":job,"status":"ready_for_review"}))
        self.assertEqual(dispatch(), (202, {"jobId":job,"status":"ready_for_review"}))
        self.assertEqual(len(requests), 1)
        self.assertEqual(set(requests[0]), {"uid","slot","jobId","receiptDigest"})
        self.assertEqual(requests[0]["jobId"], job)
        self.assertEqual(http(gateway,"catalog"), (200,b'{"items": []}'))
        status, review = http(gateway, f"jobs/{job}/review", token="local-verified")
        self.assertEqual(status, 200)
        reviewed = json.loads(review)
        self.assertEqual(reviewed["mime"], "image/gif")
        status, publication = http(gateway, f"jobs/{job}/publish","POST","local-verified",
                                   {"confirmed":True,"reviewedSha256":reviewed["sha256"]})
        self.assertEqual(status, 200)
        media = json.loads(publication)["id"]
        status, public = http(gateway, f"public/{media}")
        self.assertEqual((status, sha256(public).hexdigest()), (200, reviewed["sha256"]))
        # Use the record shape emitted by Android; no provider-specific visibility setting.
        def set_visibility(state):
            db.request("commit", {"writes": [{"update": {
                "name": db.path(f"communityAccountVisibility/{owner}"),
                "fields": fields({"state": state, "updatedAt": Timestamp(created),
                                  "source": "firebase-owner-visibility"}),
            }}]})

        set_visibility("hidden")
        self.assertEqual(http(gateway, f"public/{media}")[0], 404)
        self.assertEqual(http(gateway, "catalog"), (200, b'{"items": []}'))
        self.assertEqual(http(gateway, f"jobs/{job}/publish", "POST", "local-verified",
                              {"confirmed":True,"reviewedSha256":reviewed["sha256"]})[0], 403)
        set_visibility("visible")
        self.assertEqual(http(gateway, f"public/{media}"), (200, public))
        self.assertEqual([item["id"] for item in json.loads(http(gateway, "catalog")[1])["items"]], [media])
        job_path, acct, shared = tuple(db.path(path) for path in (
            f"expertV2TrustedJobs/{owner}-{job}", f"expertV2QuotaAccount/2026-12-11-{owner}",
            "expertV2QuotaCommunity/2026-12-11"))
        observed = {row["found"]["name"]:decode_fields(row["found"]["fields"])
                    for row in db.request("batchGet", {"documents":[job_path,acct,shared]})}
        self.assertEqual((observed[job_path]["provider"], observed[job_path]["generation"]), ("backup", 2))
        self.assertEqual(observed[acct]["requests"], 1)
        self.assertEqual((observed[shared]["renders"], observed[shared]["primary"]), (2,1))
