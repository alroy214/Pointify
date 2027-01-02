"""Unit-level WSGI coverage for the durable Expert owner-scoped endpoint."""
import io
import json
import unittest
from datetime import datetime, timezone
from hashlib import sha256
from types import SimpleNamespace

from durable_publisher import stamp
from expert_catalog import PublicExpertCatalog
from http_gateway import create_gateway


class Store:
    def __init__(self):
        self.docs = {}
        self.erasure_open = True

    def read(self, tx, *paths, **kwargs):
        assert tx == "snapshot" and kwargs.get("require_complete") is True
        return [SimpleNamespace(fields=self.docs[path]) if path in self.docs else None for path in paths]

    def native_writer_open(self, tx, owner):
        return tx == "snapshot" and owner in ("alice", "bob") and self.erasure_open

    def transact(self, callback, *, read_only):
        assert read_only
        answer, writes = callback("snapshot")
        assert not writes
        return answer


class OwnCatalogTest(unittest.TestCase):
    def setUp(self):
        self.store = Store()
        self.now = datetime(2026, 12, 22, tzinfo=timezone.utc)
        self.store.docs.update({
            ("config", "community"): dict(enabled=True, publicReadEnabled=True),
            ("config", "expertMedia"): dict(enabled=True, publicReadEnabled=True, pilotUids=["alice", "bob"]),
            ("members", "alice"): {},
            ("members", "bob"): {},
        })
        self.app = create_gateway(None, PublicExpertCatalog(self.store, b"x" * 32, lambda: self.now),
                                  lambda token: {"uid": token.split(".")[0], "email_verified": token.endswith(".ok")})

    def add(self, owner, slot):
        ident = f"{owner}_{slot}"
        at = stamp(self.now)
        self.store.docs[("expertCatalog", ident)] = dict(
            ownerUid=owner, status="published", mime="image/png", category="creative", createdAt=at)
        self.store.docs[("expertPublications", ident)] = dict(
            ownerUid=owner, slot=str(slot), title=f"Pointer {slot}", description="", category="creative",
            version=1, pointer={"x": 0, "y": 0}, hasImage=False, status="published", rating=0, updatedAt=at)
        self.store.docs[("expertPublications", ident, "media", "current")] = dict(
            mime="image/png", hotspotX=0, hotspotY=0, schema=1, sha256="a" * 64, validatedAt=at)
        return ident

    def post(self, payload, token="alice.t.ok"):
        body = json.dumps(payload).encode()
        env = {"PATH_INFO": "/v1/community/expert/my-catalog", "REQUEST_METHOD": "POST",
               "CONTENT_TYPE": "application/json", "CONTENT_LENGTH": str(len(body)), "wsgi.input": io.BytesIO(body)}
        if token:
            env["HTTP_AUTHORIZATION"] = "Bearer " + token
        statuses = []
        result = self.app(env, lambda status, headers: statuses.append(status))
        return int(statuses[0].split(" ")[0]), json.loads(b"".join(result))

    def test_only_bearer_owner_and_owner_bound_pages(self):
        first, second = self.add("alice", 2), self.add("alice", 1)
        self.add("bob", 3)
        code, page = self.post({"limit": 1})
        self.assertEqual(code, 200)
        self.assertEqual([row["id"] for row in page["items"]], [first])
        token = page["nextCursor"]
        self.assertTrue(token)
        next_code, next_page = self.post({"limit": 1, "cursor": token})
        self.assertEqual(next_code, 200)
        self.assertEqual([row["id"] for row in next_page["items"]], [second])
        self.assertIsNone(next_page["nextCursor"])
        self.assertEqual(self.post({"limit": 1, "cursor": token}, "bob.t.ok")[0], 409)
        self.assertEqual(self.post({"limit": 1, "ownerUid": "bob"})[0], 409)
        self.assertEqual(self.post({"limit": 1}, None)[0], 401)
        self.assertEqual(self.post({"limit": 1}, "alice.t.unverified")[0], 401)

    def test_stale_hidden_erased_and_missing_media_are_not_returned(self):
        ident = self.add("alice", 1)
        parent = self.store.docs[("expertPublications", ident)]
        parent["publicationVisibility"] = "hidden"
        self.assertEqual(self.post({"limit": 5})[1]["items"], [])
        del parent["publicationVisibility"]
        marker = ("communityAccountVisibility", sha256(b"alice").hexdigest())
        self.store.docs[marker] = {"state": "hidden"}
        self.assertEqual(self.post({"limit": 5})[1]["items"], [])
        del self.store.docs[marker]
        self.store.erasure_open = False
        self.assertEqual(self.post({"limit": 5})[0], 409)
        self.store.erasure_open = True
        del self.store.docs[("expertPublications", ident, "media", "current")]
        self.assertEqual(self.post({"limit": 5})[1]["items"], [])


if __name__ == "__main__":
    unittest.main()
