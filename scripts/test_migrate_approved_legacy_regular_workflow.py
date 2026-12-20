"""Offline checks for the fixed protected legacy migration caller."""
from email.message import Message
from io import BytesIO
import unittest
from unittest.mock import patch

from firebase_gallery_catalog import Unavailable
import migrate_approved_legacy_regular_workflow as migration


class Response(BytesIO):
    status = 200

    def __init__(self, payload, *, origin=migration.ENDPOINT, length=None, encoded=None):
        super().__init__(payload)
        self.origin = origin
        self.headers = Message()
        self.headers["Content-Type"] = "application/json"
        if length != "":
            self.headers["Content-Length"] = str(len(payload) if length is None else length)
        if encoded is not None:
            self.headers["Content-Encoding"] = encoded

    def geturl(self):
        return self.origin


class LegacyCallerTests(unittest.TestCase):
    def test_fixed_post_uses_only_exact_job_and_approved_count(self):
        environment = dict(migration._EXPECTED)
        for count in (0, 3):
            with patch.object(migration, "_mint_job_token", return_value="fixture.signed.jwt") as mint, \
                    patch.object(migration, "build_opener") as opener:
                opener.return_value.open.return_value = Response(f'{{"schema":1,"migrated":{count}}}'.encode())
                self.assertEqual(count, migration.migrate_once_from_workflow(environment))
                mint.assert_called_once_with(environment, migration.AUDIENCE)
                opener.return_value.open.assert_called_once()
                request = opener.return_value.open.call_args.args[0]
                self.assertEqual((migration.ENDPOINT, "POST", b"{}"),
                                 (request.full_url, request.get_method(), request.data))
                self.assertEqual("Bearer fixture.signed.jwt", request.get_header("Authorization"))
                self.assertEqual("application/json", request.get_header("Content-type"))

    def test_wrong_identity_never_mints(self):
        with patch.object(migration, "_mint_job_token") as mint:
            for key in migration._EXPECTED:
                with self.assertRaises(Unavailable):
                    migration.migrate_once_from_workflow(dict(migration._EXPECTED) | {key: "wrong"})
            mint.assert_not_called()

    def test_partial_private_ambiguous_and_bad_transport_never_retry(self):
        exact = b'{"schema":1,"migrated":3}'
        cases = (
            Response(b'{"schema":1,"migrated":1}'), Response(b'{"schema":1,"migrated":2}'),
            Response(b'{"schema":1,"migrated":true}'),
            Response(b'{"schema":1,"migrated":3,"identifier":"private"}'),
            Response(b'{"schema":1,"migrated":0,"migrated":3}'),
            Response(exact + b"x", length=len(exact)),
            Response(exact, length=""), Response(exact, encoded="gzip"),
            Response(exact, origin="https://example.invalid"),
            Response(exact, length=257),
        )
        for response in cases:
            with patch.object(migration, "_mint_job_token", return_value="fixture.signed.jwt"), \
                    patch.object(migration, "build_opener") as opener:
                opener.return_value.open.return_value = response
                with self.assertRaises(Unavailable):
                    migration.migrate_once_from_workflow(dict(migration._EXPECTED))
                opener.return_value.open.assert_called_once()
