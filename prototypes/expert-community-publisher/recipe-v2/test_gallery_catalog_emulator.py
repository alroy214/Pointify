"""Opt-in Expert gallery REST contract against an isolated demo Firestore."""
from base64 import b64decode
from hashlib import sha256
from io import BytesIO
import json
from importlib.util import module_from_spec, spec_from_file_location
import os
from pathlib import Path
import unittest
from unittest.mock import patch
from uuid import uuid4

from firestore_claim import EmulatorFirestore
from firestore_server import Timestamp, fields
from publication_gateway import BASE, make_publication_wsgi


@unittest.skipUnless(os.getenv("POINTIFY_V2_EMULATOR_PORT"), "isolated emulator required")
class ExpertGalleryEmulatorTest(unittest.TestCase):
    def test_vector_projection_orders_first_publication_not_draft_or_edit_time(self):
        root = Path(__file__).resolve().parents[3]
        spec = spec_from_file_location("gallery_guest", root / "scripts/check-readme-gallery-guest.py")
        guest = module_from_spec(spec)
        spec.loader.exec_module(guest)
        db = EmulatorFirestore(int(os.environ["POINTIFY_V2_EMULATOR_PORT"]), "demo-" + uuid4().hex)

        def put(name, published=None, status="published", draft_day=1, edit_day=8):
            record = dict(status=status,
                          createdAt=Timestamp(f"2026-12-{draft_day:02d}T10:00:00Z"),
                          updatedAt=Timestamp(f"2026-12-{edit_day:02d}T10:00:00Z"))
            if published:
                record["publishedAt"] = Timestamp(published)
            db.request("commit", {"writes": [{"update": {"name": db.path(f"designs/{name}"),
                                                       "fields": fields(record)}}]})

        def results():
            rows = db.request("runQuery", {"structuredQuery": guest.vector_publication_query()})
            with patch.object(guest, "DATABASE", db.database + "/documents"):
                return [key for key, _ in guest.vector_candidates(json.dumps(rows).encode())]

        earlier = "2026-12-12T11:00:00Z"
        later = "2026-12-13T11:00:00Z"
        put("older", earlier, draft_day=8, edit_day=17)
        put("first", later, draft_day=2)
        put("second", later, draft_day=1)
        put("legacy", draft_day=16, edit_day=17)
        put("hidden", "2026-12-15T11:00:00Z", status="hidden")
        self.assertEqual(results(), ["second", "first", "older"])
        put("second", later, status="hidden", edit_day=16)
        self.assertEqual(results(), ["first", "older"])
        put("second", later, edit_day=17)
        self.assertEqual(results(), ["second", "first", "older"])

    def test_gallery_pages_past_hidden_owners_and_direct_links_respect_hide_and_delete(self):
        db = EmulatorFirestore(int(os.environ["POINTIFY_V2_EMULATOR_PORT"]), "demo-" + uuid4().hex)
        app = make_publication_wsgi(db, lambda _: self.fail("public gallery used authentication"))
        hidden = "a" * 64
        visible = "b" * 64
        image = b64decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGP4z8DwHwAFAAH/iZk9HQAAAABJRU5ErkJggg==")
        metadata = dict(status="published", mime="image/png", payload=image,
                        sha256=sha256(image).hexdigest(), hotspotX=.25, hotspotY=.25)

        def commit(records):
            db.request("commit", {"writes": [{"update": {"name": db.path(name), "fields": fields(data)}}
                                             for name, data in records.items()]})

        def get(path):
            status = []
            body = b"".join(app({"PATH_INFO": BASE + path, "REQUEST_METHOD": "GET",
                                 "wsgi.input": BytesIO()}, lambda code, headers: status.append(int(code[:3]))))
            return status[0], body

        root = Path(__file__).resolve().parents[3]
        spec = spec_from_file_location("community_gallery_render", root / "scripts/community_gallery_render.py")
        renderer = module_from_spec(spec)
        spec.loader.exec_module(renderer)
        readme = (root / "README.md").read_text()

        def render_current(existing):
            code, contents = get("gallery-catalog")
            if code != 200:
                return renderer.render(existing, None)
            pairs = []
            for entry in json.loads(contents)["items"]:
                identifier = entry["id"]
                preview, file = f"public/{identifier}", f"gallery-download/{identifier}"
                self.assertEqual(get(preview), (200, image))
                self.assertEqual(get(file)[0], 200)
                pairs.append((renderer.EXPERT_ORIGIN + preview, renderer.EXPERT_ORIGIN + file))
            return renderer.render(existing, pairs)

        rows = {"config/community": dict(enabled=True, publicReadEnabled=True),
                "config/expertRecipeQueue": dict(enabled=True, galleryCatalogEnabled=True),
                "communityAccountVisibility/" + hidden: {"state": "hidden"},
                "expertV2PublicFeed/recent": {"ids": []}}
        for i in range(23):
            rows[f"expertV2PublicMedia/{i:064x}"] = metadata | {
                "ownerKey": hidden if i >= 3 else visible,
                "publishedAt": Timestamp(f"2026-12-12T13:00:{i:02d}Z"),
            }
        commit(rows)
        status, body = get("gallery-catalog")
        self.assertEqual(status, 200)
        self.assertEqual([item["id"] for item in json.loads(body)["items"]], [f"{i:064x}" for i in (2, 1, 0)])
        direct = f"public/{2:064x}"
        self.assertEqual(get(direct), (200, image))
        download = f"gallery-download/{2:064x}"
        populated = render_current(readme)
        self.assertIn(renderer.EXPERT_ORIGIN + direct, populated)
        self.assertIn(renderer.EXPERT_ORIGIN + download, populated)
        self.assertEqual(populated, render_current(populated))
        status, body = get(download)
        self.assertEqual(status, 200)
        fixture = Path(__file__).resolve().parents[3] / "app/src/androidTest/assets/qa/expert-gallery-cursor.pointify"
        self.assertEqual(body, fixture.read_bytes())
        profile = json.loads(body)
        self.assertEqual((profile["format"], profile["version"], profile["shape"]),
                         ("pointify-profile", 1, "Arrow"))
        self.assertEqual((profile["x"], profile["y"]), (.25, .25))
        self.assertEqual(b64decode(profile["image"], validate=True), image)
        commit({"config/expertRecipeQueue": dict(enabled=True, galleryCatalogEnabled=False)})
        self.assertEqual(get(download)[0], 404)
        self.assertEqual(get(direct), (200, image))
        with self.assertRaisesRegex(ValueError, "authoritative"):
            render_current(populated)
        commit({"config/expertRecipeQueue": dict(enabled=True, galleryCatalogEnabled=True)})
        gif = b"GIF89a-demo"
        commit({f"expertV2PublicMedia/{3:064x}": metadata | {
            "payload": gif, "mime": "image/gif", "sha256": sha256(gif).hexdigest(),
            "ownerKey": visible, "publishedAt": Timestamp("2026-12-12T13:00:03Z"),
        }})
        self.assertEqual(get(f"gallery-download/{3:064x}")[0], 404)
        self.assertEqual(get(f"public/{3:064x}"), (200, gif))
        status, body = get("gallery-catalog")
        self.assertEqual(status, 200)
        self.assertEqual([item["id"] for item in json.loads(body)["items"]], [f"{i:064x}" for i in (2, 1, 0)])
        db.request("commit", {"writes": [{"delete": db.path(f"expertV2PublicMedia/{3:064x}")}]})
        self.assertEqual(json.loads(get("catalog")[1]), {"items": []})
        commit({"communityAccountVisibility/" + visible: {"state": "hidden"}})
        self.assertEqual(get(direct)[0], 404)
        self.assertEqual(get(download)[0], 404)
        self.assertEqual(json.loads(get("gallery-catalog")[1]), {"items": []})
        empty = render_current(populated)
        self.assertNotIn(renderer.EXPERT_ORIGIN, empty)
        self.assertEqual(empty.split(renderer.BEGIN)[0], readme.split(renderer.BEGIN)[0])
        self.assertEqual(empty.split(renderer.END)[1], readme.split(renderer.END)[1])

        # Delete a hidden publication, then restore the owner. Only retained designs may return.
        db.request("commit", {"writes": [{"delete": db.path(f"expertV2PublicMedia/{2:064x}")}]})
        commit({"communityAccountVisibility/" + visible: {"state": "visible"}})
        status, body = get("gallery-catalog")
        self.assertEqual(status, 200)
        self.assertEqual([item["id"] for item in json.loads(body)["items"]], [f"{i:064x}" for i in (1, 0)])
        self.assertEqual(get(direct)[0], 404)
        self.assertEqual(get(download)[0], 404)
        self.assertEqual(get(f"public/{1:064x}"), (200, image))
        self.assertEqual(get(f"gallery-download/{1:064x}")[0], 200)
        restored = render_current(empty)
        self.assertNotIn(renderer.EXPERT_ORIGIN + direct, restored)
        self.assertNotIn(renderer.EXPERT_ORIGIN + download, restored)
        self.assertIn(renderer.EXPERT_ORIGIN + f"gallery-download/{1:064x}", restored)
