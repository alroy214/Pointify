"""Hosted anonymous Expert visibility follows the existing per-item owner marker."""
from hashlib import sha256
import json
import unittest

from firestore_server import fields
from publication_gateway import BASE, make_publication_wsgi


OWNER, ITEM, SIBLING, LEGACY = (letter * 64 for letter in "abcd")
PNG = b"synthetic exact PNG payload"


class SnapshotFirestore:
    def __init__(self):
        media = {
            "status": "published", "mime": "image/png", "sha256": sha256(PNG).hexdigest(),
            "hotspotX": .25, "hotspotY": .5, "payload": PNG,
        }
        self.rows = {
            "config/community": {"enabled": True, "publicReadEnabled": True},
            "config/expertRecipeQueue": {"enabled": True},
            "expertV2PublicFeed/recent": {"ids": [ITEM, SIBLING, LEGACY]},
            "expertV2PublicMedia/" + ITEM: dict(media, ownerKey=OWNER, publicationVisibility="visible"),
            "expertV2PublicMedia/" + SIBLING: dict(media, ownerKey=OWNER),
            "expertV2PublicMedia/" + LEGACY: media,
        }
        self.active = False

    def path(self, name):
        return name

    def request(self, action, body):
        if action == "beginTransaction":
            assert not self.active and body == {"options": {"readOnly": {}}}
            self.active = True
            return {"transaction": "fixture"}
        assert self.active and body["transaction"] == "fixture"
        if action == "rollback":
            self.active = False
            return {}
        assert action == "batchGet"
        mask = body.get("mask", {}).get("fieldPaths")
        return [
            {"found": {"name": name, "fields": fields({
                key: value for key, value in self.rows[name].items() if mask is None or key in mask
            })}} if name in self.rows else {"missing": name}
            for name in body["documents"]
        ]


class ExpertGuestVisibilityTest(unittest.TestCase):
    def setUp(self):
        self.db = SnapshotFirestore()
        self.app = make_publication_wsgi(self.db, lambda _: self.fail("anonymous request does not authenticate"))

    def get(self, path):
        seen = []
        answer = b"".join(self.app({"PATH_INFO": BASE + path, "REQUEST_METHOD": "GET"},
                                  lambda status, _: seen.append(int(status.split()[0]))))
        self.assertFalse(self.db.active)
        return seen[0], answer

    def members(self):
        status, data = self.get("catalog")
        self.assertEqual(status, 200)
        items = json.loads(data)["items"]
        self.assertTrue(all("publicationVisibility" not in item and "ownerKey" not in item for item in items))
        return [item["id"] for item in items]

    def test_hide_and_restore_do_not_revoke_siblings_or_legacy(self):
        source = self.db.rows["expertV2PublicMedia/" + ITEM]
        self.assertEqual(self.members(), [ITEM, SIBLING, LEGACY])
        self.assertEqual(self.get("public/" + ITEM), (200, PNG))
        source["publicationVisibility"] = "hidden"
        self.assertEqual(self.members(), [SIBLING, LEGACY])
        self.assertEqual(self.get("public/" + ITEM), (404, b'{"status":"not_found"}'))
        for ident in (SIBLING, LEGACY):
            self.assertEqual(self.get("public/" + ident), (200, PNG))
        source["publicationVisibility"] = "visible"
        self.assertEqual(self.members(), [ITEM, SIBLING, LEGACY])
        self.assertEqual(self.get("public/" + ITEM), (200, PNG))

    def test_malformed_marker_denies_and_existing_public_policy_still_applies(self):
        source = self.db.rows["expertV2PublicMedia/" + ITEM]
        for malformed in (None, "", False, "unknown"):
            source["publicationVisibility"] = malformed
            self.assertEqual(self.members(), [SIBLING, LEGACY])
            self.assertEqual(self.get("public/" + ITEM)[0], 404)
        del source["publicationVisibility"]
        self.db.rows["config/expertRecipeQueue"]["requireAttributedPublicMedia"] = True
        self.assertEqual(self.members(), [ITEM, SIBLING])
        self.assertEqual(self.get("public/" + LEGACY)[0], 404)
        self.db.rows["config/community"]["publicReadEnabled"] = False
        self.assertEqual(self.get("catalog")[0], 404)
        self.assertEqual(self.get("public/" + ITEM)[0], 404)
