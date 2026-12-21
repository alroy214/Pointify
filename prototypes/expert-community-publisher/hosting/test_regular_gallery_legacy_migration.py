"""Offline migrated writer authorization and fixed request scope."""
from io import BytesIO
import json
from time import time
from types import SimpleNamespace
import unittest
from unittest.mock import Mock

from cryptography.hazmat.primitives.asymmetric import rsa
import jwt

import regular_gallery_legacy_migration as migration
from regular_gallery_github_read import ISSUER

RAW = '["fixture_first_1","fixture_second_1","fixture_third_1"]'


class LegacyMigrationRouteTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.key = rsa.generate_private_key(public_exponent=65537, key_size=2048)

    def setUp(self):
        self.writer = Mock(return_value=SimpleNamespace(prefix=migration.PREFIX, catalog_snapshot=False))
        self.migrate = Mock(return_value=3)
        self.selectors = migration.approved_selectors(RAW)
        self.jwks = Mock(get_signing_key=Mock(return_value=SimpleNamespace(key=self.key.public_key())))

    def request(self, *, body=b"{}", claims=None, enabled=True):
        now = int(time())
        token = jwt.encode(migration.CLAIMS | {"iss": ISSUER, "aud": migration.AUDIENCE, "iat": now,
                           "nbf": now - 1, "exp": now + 300} | (claims or {}),
                           self.key, algorithm="RS256", headers={"kid": "fixture"})
        app = migration._make_migration(self.writer, self.selectors, "f" * 64, self.jwks,
                                        enabled=enabled, migrate=self.migrate)
        status = []
        result = b"".join(app({"PATH_INFO": migration.ROUTE, "REQUEST_METHOD": "POST",
                               "CONTENT_TYPE": "application/json", "CONTENT_LENGTH": str(len(body)),
                               "wsgi.input": BytesIO(body), "HTTP_AUTHORIZATION": "Bearer " + token},
                              lambda s, _: status.append(s)))
        return status[0], json.loads(result)

    def test_fixed_approved_config_and_no_selector_from_caller(self):
        self.assertIsNone(migration.approved_selectors('["a_1","a_1","x_1"]'))
        self.assertIsNone(migration.approved_selectors('["a_1","b_1"]'))
        self.assertEqual("400 Bad Request", self.request(body=b'{"id":"unreviewed_1"}')[0])
        self.writer.assert_not_called()
        self.assertEqual(("200 OK", {"schema": 1, "migrated": 3}), self.request())
        self.migrate.assert_called_once_with(self.writer.return_value, self.selectors, native_pin="f" * 64)

    def test_never_uses_catalog_or_new_actor_to_write(self):
        for claims in ({"environment": "pointify-preview-cursor-library-readonly"}, {"actor_id": "1"},
                       {"workflow_ref": migration.WORKFLOW.replace("community-legacy-regular-migration", "community-cursor-library")},
                       {"aud": "urn:pointify:render:preview:gallery-library:v1"}):
            self.assertEqual("403 Forbidden", self.request(claims=claims)[0])
        self.assertEqual("404 Not Found", self.request(enabled=False)[0])
        self.writer.assert_not_called()
        self.migrate.assert_not_called()

    def test_retries_surface_only_zero_and_fail_closed_on_partial_or_unavailable(self):
        self.migrate.return_value = 0
        self.assertEqual(("200 OK", {"schema": 1, "migrated": 0}), self.request())
        self.migrate.return_value = 1
        self.assertEqual(("503 Service Unavailable", {"status": "unavailable"}), self.request())
