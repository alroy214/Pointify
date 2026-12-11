from datetime import datetime, timedelta, timezone
from hashlib import sha256
from io import BytesIO
import json
import os
from pathlib import Path
import unittest
from uuid import uuid4
from unittest.mock import patch

from firestore_claim import EmulatorFirestore
from publication_gateway import BASE, make_publication_wsgi
from firestore_server import Timestamp, decode_fields, fields
from pointify_recipe_worker import WORKER_PATH, make_wsgi
from pointify_sprite_renderer import PointifySpriteRenderer


@unittest.skipUnless(os.getenv("POINTIFY_V2_EMULATOR_PORT") and os.getenv("POINTIFY_SPRITE_ASSETS"),
                     "exact assets and the isolated Firestore emulator are required")
class WorkerTest(unittest.TestCase):
    def test_original_gif_recipe_becomes_private_review_not_public(self):
        self._verify_render_and_publication(failover=False)

    def test_primary_failure_routes_once_to_backup_and_publishes_exact_gif(self):
        self._verify_render_and_publication(failover=True)

    def _verify_render_and_publication(self, *, failover):
        db = EmulatorFirestore(int(os.environ["POINTIFY_V2_EMULATOR_PORT"]), "demo-" + uuid4().hex)
        assets = Path(os.environ["POINTIFY_SPRITE_ASSETS"])
        engine = PointifySpriteRenderer(assets, Path(os.environ["POINTIFY_SPRITE_NATIVE"]))
        vocab = json.loads((assets / "vocab.json").read_text())
        uid = "verified-test-owner"
        recipe = dict(version=2, model=1, tokenIds=[vocab["red"], vocab["dragon"]] + [0]*10,
                      seed=42, format=1, motion=1, hotX=9, hotY=9)
        utc = datetime(2026, 12, 11, 1, tzinfo=timezone.utc)
        created = "2026-12-11T00:59:00Z"
        db.request("commit", {"writes": [
            {"update": {"name": db.path(name), "fields": fields(values)}} for name, values in (
                ("config/community", {"enabled": True, "writesEnabled": True, "publicReadEnabled": True}),
                ("config/expertRecipeQueue", {"enabled": True, "pilotUids": [uid],
                                             "pilotName": "synthetic-pointify-e2e"}),
                (f"expertRecipeRequests/{uid}/slots/1",
                 {"recipe": recipe, "ownerUid": uid, "createdAt": Timestamp(created)}),
            )
        ]})
        key = "a" * 40
        app = make_wsgi(db, engine, key, clock=lambda: utc)
        def send(payload, bearer=key, role="primary", receipt=None):
            raw = json.dumps(payload).encode()
            output = []
            env = dict(PATH_INFO=WORKER_PATH, REQUEST_METHOD="POST", CONTENT_LENGTH=str(len(raw)),
                       CONTENT_TYPE="application/json", HTTP_AUTHORIZATION="Bearer " + bearer)
            env.update({"wsgi.input": BytesIO(raw), "pointify.host_role": role})
            if receipt is not None:
                env["pointify.expected_receipt"] = receipt
            reply = b"".join(app(env, lambda state, _: output.append(int(state.split()[0]))))
            return output[0], json.loads(reply)
        self.assertEqual(send(dict(uid=uid, slot=1), bearer="x")[0], 403)
        self.assertEqual(send(dict(uid=uid, slot=1), receipt=("stale-path", created))[0], 400)
        self.assertEqual(send(dict(uid=uid, slot=1, file="not-a-recipe"))[0], 400)
        if failover:
            with patch("pointify_recipe_worker.render_recipe_v2", side_effect=TimeoutError):
                self.assertEqual(send(dict(uid=uid, slot=1))[0], 503)
            self.assertEqual(send(dict(uid=uid, slot=1), role="backup")[0], 202)
            utc += timedelta(minutes=3)
            status, reply = send(dict(uid=uid, slot=1), role="backup")
            self.assertEqual(send(dict(uid=uid, slot=1), role="backup")[0], 202)
        else:
            status, reply = send(dict(uid=uid, slot=1))
        self.assertEqual(status, 200)
        self.assertEqual(reply["status"], "ready_for_review")
        self.assertEqual(send(dict(uid=uid, slot=1))[0], 202)
        self.assertEqual(send(dict(uid="not-a-pilot", slot=1))[0], 403)
        owner = sha256(uid.encode()).hexdigest()
        job = sha256(f"1:{created}".encode()).hexdigest()
        ident = f"{owner}-{job}"
        if failover:
            job_row, = db.request("batchGet", {"documents": [db.path(f"expertV2TrustedJobs/{ident}")]})
            trusted = decode_fields(job_row["found"]["fields"])
            self.assertEqual((trusted["provider"], trusted["generation"], trusted["status"]),
                             ("backup", 2, "ready"))
        private = db.path(f"expertV2PrivateReviews/{ident}")
        public = db.path(f"expertCatalog/{ident}")
        rows = db.request("batchGet", {"documents": [private, public]})
        self.assertIn(public, [row.get("missing") for row in rows])
        stored, = [decode_fields(row["found"]["fields"]) for row in rows if "found" in row]
        self.assertEqual(stored["mime"], "image/gif")
        self.assertEqual(sha256(stored["payload"]).hexdigest(), reply["sha256"])
        def verify(token):
            if token == "owner":
                return {"uid": uid, "email_verified": True}
            if token == "unverified":
                return {"uid": uid, "email_verified": False}
            if token == "different":
                return {"uid": "somebody-else", "email_verified": True}
            raise ValueError()

        gateway = make_publication_wsgi(db, verify, clock=lambda: utc)
        def request(path, method="GET", token=None, data=None, service=gateway):
            payload = b"" if data is None else json.dumps(data).encode()
            env = {"PATH_INFO": BASE + path, "REQUEST_METHOD": method,
                   "CONTENT_TYPE": "application/json", "CONTENT_LENGTH": str(len(payload)),
                   "wsgi.input": BytesIO(payload)}
            if token:
                env["HTTP_AUTHORIZATION"] = "Bearer " + token
            status = []
            answer = b"".join(service(env, lambda state, _: status.append(int(state.split()[0]))))
            return status[0], answer

        from base64 import b64decode
        publication_id = sha256(ident.encode()).hexdigest()
        self.assertEqual(request("catalog"), (200, b'{"items": []}'))
        self.assertEqual(request(f"public/{publication_id}")[0], 404)
        self.assertEqual(request(f"jobs/{job}/review", token="different")[0], 403)
        self.assertEqual(request(f"jobs/{job}/review", token="unverified")[0], 403)
        attestation = f"jobs/{job}/acceptance-receipt"
        self.assertEqual(request(attestation)[0], 403)
        self.assertEqual(request(attestation, token="different")[0], 403)
        code, proof = request(attestation, token="owner")
        self.assertEqual(code, 200)
        self.assertEqual(json.loads(proof), {
            "jobId": job, "provider": "backup" if failover else "primary",
            "renderer": "render" if failover else "vercel",
            "generation": 2 if failover else 1, "reviewSha256": reply["sha256"],
            "priorPrimaryOutcome": "lease_expired" if failover else None,
        })
        status, slot = request("slots/1", token="owner")
        self.assertEqual((status, json.loads(slot)), (200, {"jobId": job, "status": "ready_for_review"}))
        status, preview = request(f"jobs/{job}/review", token="owner")
        self.assertEqual(status, 200)
        self.assertEqual(b64decode(json.loads(preview)["payloadBase64"]), stored["payload"])
        confirm = {"confirmed": True, "reviewedSha256": reply["sha256"]}
        uri = f"jobs/{job}/publish"
        self.assertEqual(request(uri, "POST", "owner", confirm | {"confirmed": False})[0], 400)
        self.assertEqual(request(uri, "POST", "owner", confirm | {"reviewedSha256": "0"*64})[0], 409)
        self.assertEqual(request(uri, "POST", "owner", confirm | {"file": "import.gif"})[0], 400)
        late = make_publication_wsgi(db, verify, clock=lambda: utc + timedelta(minutes=16))
        self.assertEqual(request(uri, "POST", "owner", confirm, late)[0], 404)
        status, result = request(uri, "POST", "owner", confirm)
        self.assertEqual((status, json.loads(result)), (200, {"status": "published", "id": publication_id}))
        self.assertEqual(request(uri, "POST", "owner", confirm), (status, result))
        self.assertEqual(json.loads(request("catalog")[1]), {"items": [{
            "id": publication_id, "mime": stored["mime"], "sha256": reply["sha256"],
            "hotspotX": stored["hotspotX"], "hotspotY": stored["hotspotY"],
        }]})
        self.assertEqual(request(f"public/{publication_id}"), (200, stored["payload"]))
        # An index entry is not permission. Retired data must vanish from guest browsing.
        db.request("commit", {"writes": [{
            "update": {"name": db.path(f"expertV2PublicMedia/{publication_id}"),
                       "fields": fields({"status": "hidden"})},
            "updateMask": {"fieldPaths": ["status"]},
        }]})
        self.assertEqual(json.loads(request("catalog")[1]), {"items": []})
        self.assertEqual(request(f"public/{publication_id}")[0], 404)

