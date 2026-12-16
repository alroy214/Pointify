from base64 import b64decode
from io import BytesIO
from datetime import datetime, timedelta, timezone
from hashlib import sha256
import json
import os
from pathlib import Path
import unittest
from unittest.mock import patch
from uuid import uuid4

from firestore_claim import EmulatorFirestore
from firestore_server import Timestamp, decode_fields, fields
from pointify_recipe_worker import make_wsgi
from pointify_sprite_renderer import PointifySpriteRenderer
from publication_gateway import make_publication_wsgi
from trusted_dispatch import make_dispatch_wsgi


@unittest.skipUnless(os.getenv("POINTIFY_V2_EMULATOR_PORT") and os.getenv("POINTIFY_SPRITE_ASSETS")
                     and os.getenv("POINTIFY_SPRITE_NATIVE"),
                     "isolated Firestore and pre-verified native model required")
class DispatchEmulatorTest(unittest.TestCase):
    def test_verified_android_entry_renders_original_receipt_on_independent_backup(self):
        port = int(os.environ["POINTIFY_V2_EMULATOR_PORT"])
        db = EmulatorFirestore(port, "demo-" + uuid4().hex)
        assets = Path(os.environ["POINTIFY_SPRITE_ASSETS"])
        engine = PointifySpriteRenderer(assets, Path(os.environ["POINTIFY_SPRITE_NATIVE"]))
        vocab = json.loads((assets / "vocab.json").read_text())
        uid, key = "local-owner", "test-only-key-" * 3
        now = datetime(2026, 12, 11, 0, 1, tzinfo=timezone.utc)
        created = "2026-12-11T00:00:00Z"
        job = sha256(f"1:{created}".encode()).hexdigest()
        owner = sha256(uid.encode()).hexdigest()
        recipe = {"version": 2, "model": 1, "tokenIds": [vocab["red"], vocab["dragon"]] + [0] * 10,
                  "seed": 42, "format": 1, "motion": 1, "hotX": 9, "hotY": 9}
        db.request("commit", {"writes": [{"update": {"name": db.path(path), "fields": fields(data)}}
            for path, data in {
                "config/community": {"enabled": True, "writesEnabled": True, "publicReadEnabled": True},
                "config/expertRecipeQueue": {"enabled": True, "pilotUids": [uid]},
                f"expertRecipeRequests/{uid}/slots/1":
                    {"ownerUid": uid, "createdAt": Timestamp(created), "recipe": recipe},
            }.items()]})
        def verify(token):
            return {"uid": uid, "email_verified": token == "local-verified"}
        expected = make_wsgi(db, engine, key, clock=lambda: now)
        seen = []
        def handler(env, start):
            seen.append((env["pointify.host_role"], env["pointify.expected_receipt"]))
            return expected(env, start)
        primary, backup = (make_dispatch_wsgi(db, verify, handler, role=r, dispatcher_key=key,
                         clock=lambda: now) for r in ("primary", "backup"))
        review = make_publication_wsgi(db, verify, clock=lambda: now)
        def call(app, uri="slots/1/dispatch", method="POST", *, data=None,
                 bearer="local-verified", binary=False):
            status = []
            payload = b"" if data is None else json.dumps(data).encode()
            raw = b"".join(app({"PATH_INFO": "/v2/community/expert/" + uri,
                "REQUEST_METHOD": method, "HTTP_AUTHORIZATION": "Bearer " + bearer if bearer else "",
                "CONTENT_LENGTH": str(len(payload)), "CONTENT_TYPE": "application/json",
                "wsgi.input": BytesIO(payload)}, lambda code, headers: status.append(
                    (int(code.split()[0]), dict(headers)["Content-Type"]))))
            return (status[0][0], status[0][1], raw) if binary else (status[0][0], json.loads(raw))
        self.assertEqual(call(backup), (202, {"jobId": job, "status": "wait_for_primary"}))
        with patch("pointify_recipe_worker.render_recipe_v2", side_effect=TimeoutError):
            self.assertEqual(call(primary), (503, {"jobId": job, "status": "unavailable"}))
        self.assertEqual(call(backup), (202, {"jobId": job, "status": "rendering"}))
        now += timedelta(minutes=3)
        self.assertEqual(call(backup), (200, {"jobId": job, "status": "ready_for_review"}))
        self.assertEqual(call(primary), (202, {"jobId": job, "status": "ready_for_review"}))
        self.assertEqual(len(seen), 2)
        self.assertEqual([x[0] for x in seen], ["primary", "backup"])
        self.assertEqual(seen[0][1], seen[1][1])
        state, image = call(review, f"jobs/{job}/review", method="GET")
        self.assertEqual((state, image["mime"]), (200, "image/gif"))
        paths = tuple(db.path(p) for p in (
            f"expertV2TrustedJobs/{owner}-{job}",
            f"expertV2QuotaAccount/2026-12-11-{owner}",
            "expertV2QuotaCommunity/2026-12-11",
        ))
        rows = dict((x["found"]["name"], decode_fields(x["found"]["fields"])) for x in
                    db.request("batchGet", {"documents": list(paths)}))
        self.assertEqual((rows[paths[0]]["provider"], rows[paths[0]]["generation"]), ("backup", 2))
        self.assertEqual(rows[paths[1]]["requests"], 1)
        self.assertEqual((rows[paths[2]]["renders"], rows[paths[2]]["primary"]), (2, 1))
        self.assertEqual(call(review, "catalog", method="GET"), (200, {"items": []}))
        # The guest cannot retrieve a candidate before explicit approval.
        public_id = sha256(f"{owner}-{job}".encode()).hexdigest()
        public_path = f"public/{public_id}"
        publish_path = f"jobs/{job}/publish"
        self.assertEqual(call(review, public_path, method="GET", bearer="")[0], 404)
        self.assertEqual(call(review, f"jobs/{job}/review", method="GET", bearer="")[0], 403)
        reviewed_bytes = b64decode(image["payloadBase64"], validate=True)
        self.assertTrue(reviewed_bytes.startswith((b"GIF87a", b"GIF89a")))
        self.assertEqual(sha256(reviewed_bytes).hexdigest(), image["sha256"])

        # Even the verified owner cannot send media or substitute a digest.
        confirmation = {"confirmed": True, "reviewedSha256": image["sha256"]}
        self.assertEqual(call(review, publish_path, data=confirmation | {"payload": "R0lGODlh"})[0], 400)
        self.assertEqual(call(review, publish_path, data=confirmation | {"reviewedSha256": "0"*64})[0], 409)
        self.assertEqual(call(review, "catalog", method="GET", bearer=""), (200, {"items": []}))

        expected_publication = (200, {"status": "published", "id": public_id})
        self.assertEqual(call(review, publish_path, data=confirmation), expected_publication)
        # A lost response/retry cannot add another catalog entry or increment the count.
        self.assertEqual(call(review, publish_path, data=confirmation), expected_publication)
        code, catalog = call(review, "catalog", method="GET", bearer="")
        self.assertEqual(code, 200)
        self.assertEqual(catalog["items"], [{"id": public_id, **{
            k: image[k] for k in ("mime", "sha256", "hotspotX", "hotspotY")}}])
        code, mime, downloaded = call(review, public_path, method="GET", bearer="", binary=True)
        self.assertEqual((code, mime), (200, "image/gif"))
        self.assertEqual(downloaded, reviewed_bytes)
        row = db.request("batchGet", {"documents": [db.path(f"expertV2PublicationCounts/{owner}")]})[0]
        self.assertEqual(decode_fields(row["found"]["fields"])["active"], 1)

        # Closing the Expert pilot immediately denies both public routes.
        db.request("commit", {"writes": [{"update": {
            "name": db.path("config/expertRecipeQueue"),
            "fields": fields({"enabled": False, "pilotUids": [uid]})}}]})
        self.assertEqual(call(review, "catalog", method="GET", bearer="")[0], 404)
        self.assertEqual(call(review, public_path, method="GET", bearer="")[0], 404)
