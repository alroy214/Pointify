"""Synthetic Recipe V2 catalog tests; no credentials, network, or writes."""
import hashlib
import json
import unittest

from firestore_server import fields, native_erasure_operation_path
from publication_gateway import make_publication_wsgi
from test_expert_account_visibility import ExpertAccountVisibilityTest, MemoryFirestore


def digest(value):
    return hashlib.sha256(value.encode()).hexdigest()


class QueryFirestore(MemoryFirestore):
    def __init__(self):
        super().__init__()
        self.client = self
        self.query_count = 0

    def request(self, operation, body, data=None):
        if operation != "POST":
            if operation == "commit":
                raise AssertionError("catalog issued a write")
            return super().request(operation, body)
        assert body == ":runQuery" and data["transaction"] == "fixture-transaction"
        self.query_count += 1
        query = data["structuredQuery"]
        owner = query["where"]["fieldFilter"]["value"]["stringValue"]
        after = query.get("startAt", {}).get("values", [{"referenceValue": ""}])[0]["referenceValue"]
        values = sorted((path, row) for path, row in self.rows.items()
                        if path.startswith("expertV2TrustedJobs/") and row["owner"] == owner and path > after)
        return [{"document": {"name": path, "fields": fields(row)}} for path, row in values[:query["limit"]]]


class OwnerRecipeCatalogTest(unittest.TestCase):
    call = ExpertAccountVisibilityTest.call

    def setUp(self):
        self.db = QueryFirestore()
        self.verify = lambda token: {"uid": token, "email_verified": token != "unverified"}
        self.app = make_publication_wsgi(self.db, self.verify, owner_recipe_catalog=True)

    def publication(self, actor, digit):
        job = digit * 64
        owner = digest(actor)
        publication = digest(f"{owner}-{job}")
        self.db.rows[f"expertV2TrustedJobs/{owner}-{job}"] = {
            "owner": owner, "publicationId": publication, "status": "published",
            "reviewSha256": digest("verified-media"),
        }
        self.db.rows[f"expertV2PublicMedia/{publication}"] = {
            "ownerKey": owner, "status": "published", "mime": "image/png",
            "sha256": digest("verified-media"), "hotspotX": .1, "hotspotY": .2,
        }
        return publication

    def catalog(self, actor="local-owner", **request):
        (status, headers), body = self.call("my-catalog", actor=actor, data=request)
        self.assertEqual(headers["Cache-Control"], "no-store")
        return status, json.loads(body)

    def test_default_off_and_verified_principal_only(self):
        self.assertEqual(self.catalog(actor="")[0], 403)
        self.assertEqual(self.catalog(actor="unverified")[0], 403)
        self.assertEqual(self.catalog(ownerUid="other-user")[0], 400)
        self.assertEqual(self.db.query_count, 0)
        self.app = make_publication_wsgi(self.db, self.verify)
        self.assertEqual(self.catalog()[0], 404)

    def test_hidden_empty_page_does_not_drop_later_owned_item(self):
        hidden = self.publication("local-owner", "1")
        own = self.publication("local-owner", "2")
        other = self.publication("other-user", "3")
        self.db.rows[f"expertV2PublicMedia/{hidden}"]["publicationVisibility"] = "hidden"
        self.assertEqual(self.catalog(limit=1), (200, {"items": [], "nextCursor": "1" * 64}))
        status, page = self.catalog(limit=1, cursor="1" * 64)
        self.assertEqual(status, 200)
        self.assertEqual([item["id"] for item in page["items"]], [own])
        self.assertIsNone(page["nextCursor"])
        self.assertEqual([item["id"] for item in self.catalog(actor="other-user")[1]["items"]], [other])

    def test_exact_binding_account_hide_and_erasure(self):
        item = self.publication("local-owner", "2")
        self.db.rows[f"expertV2PublicMedia/{item}"]["sha256"] = digest("different")
        self.assertEqual(self.catalog()[1]["items"], [])
        self.publication("local-owner", "2")
        self.db.rows[f"communityAccountVisibility/{digest('local-owner')}"] = {"state": "hidden"}
        self.assertEqual(self.catalog()[1]["items"], [])
        del self.db.rows[f"communityAccountVisibility/{digest('local-owner')}"]
        self.db.rows["/".join(native_erasure_operation_path("local-owner"))] = {"status": "requested"}
        self.assertEqual(self.catalog()[0], 403)


if __name__ == "__main__":
    unittest.main()
