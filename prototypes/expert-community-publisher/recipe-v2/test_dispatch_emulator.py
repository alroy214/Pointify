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
        def call(app, uri="slots/1/dispatch", method="POST"):
            status = []
            raw = b"".join(app({"PATH_INFO": "/v2/community/expert/" + uri,
                "REQUEST_METHOD": method, "HTTP_AUTHORIZATION": "Bearer local-verified",
                "CONTENT_LENGTH": "0"}, lambda code, headers: status.append(int(code.split()[0]))))
            return status[0], json.loads(raw)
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
