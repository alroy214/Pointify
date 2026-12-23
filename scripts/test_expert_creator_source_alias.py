"""Synthetic read-only proof for a current Expert publication's public creator route."""
from hashlib import sha256
import json
import unittest
from unittest.mock import patch

import creator_portfolio_guest as guest
from creator_portfolio_enrollment import PREFIX, CreatorEnrollmentUnavailable, _private_owner_path
from firestore_server import Document

UID = "FixtureOwner"
OWNER_KEY = sha256(UID.encode("ascii")).hexdigest()
GENERATION = 1_700_000_000_000
ALIAS = "a" * 32
PUBLICATION = "b" * 64
MEDIA = b"verified synthetic public PNG"
DIGEST = sha256(MEDIA).hexdigest()
TX = "synthetic-snapshot"
VERSION = "2026-12-20T12:00:00Z"


class ReadOnlyState:
    prefix = PREFIX

    def __init__(self):
        self.transactions = 0
        self.rows = {
            ("config", "community"): {"enabled": True, "publicReadEnabled": True},
            ("profiles", UID): {"handle": "lunar_otter_1234", "displayName": "lunar_otter_1234"},
            ("communityAccountErasureAccountGenerations", UID): {"createdAtMs": GENERATION},
            _private_owner_path(UID, GENERATION): {"alias": ALIAS, "cursorKey": b"k" * 32},
            ("creatorPortfolioAliasEnrollments", ALIAS): {"uid": UID, "generation": GENERATION},
            ("expertV2PublicMedia", PUBLICATION): {"ownerKey": OWNER_KEY, "status": "published",
                                                   "publicationVisibility": "visible", "sha256": DIGEST},
        }

    def read(self, tx, *paths, require_complete, mask=None):
        assert tx == TX and require_complete
        rows = []
        for path in paths:
            fields = self.rows.get(path)
            if fields is not None and mask is not None:
                fields = {key: val for key, val in fields.items() if key in mask}
            rows.append(Document(VERSION, fields) if fields is not None else None)
        return rows

    def transact(self, callback, *, read_only):
        assert read_only is True
        self.transactions += 1
        result, writes = callback(TX)
        assert writes == []
        return result


class ExpertSourceAliasTest(unittest.TestCase):
    def setUp(self):
        self.db = ReadOnlyState()
        self.inventory = [(PUBLICATION, "Fixture Expert", VERSION, DIGEST, MEDIA)]

    def prove_owner(self, db, tx, publication, owner_key, *, require_complete):
        self.assertIs(db, self.db)
        self.assertEqual((tx, publication, owner_key, require_complete), (TX, PUBLICATION, OWNER_KEY, True))
        return UID

    def regular(self, db, tx, scope, check):
        self.assertIs(db, self.db)
        self.assertEqual((tx, scope.uid, scope.generation), (TX, UID, GENERATION))
        check()
        return []

    def expert(self, db, tx, scope, check):
        self.assertIs(db, self.db)
        self.assertEqual((tx, scope.uid, scope.generation), (TX, UID, GENERATION))
        check()
        return self.inventory

    def resolve(self, digest=DIGEST):
        with patch.object(guest, "resolve_expert_owner", side_effect=self.prove_owner), \
                patch.object(guest, "_regular", side_effect=self.regular), \
                patch.object(guest, "_experts", side_effect=self.expert):
            return guest.read_expert_creator_source_alias(self.db, PUBLICATION, digest)

    def test_exact_return_has_only_public_receipt_alias_digest_name_and_read_only_snapshot(self):
        original = dict(self.db.rows)
        self.assertEqual(self.resolve(), {"publicationId": PUBLICATION, "sha256": DIGEST,
                                          "alias": ALIAS, "name": "@lunar_otter_1234"})
        self.assertEqual(self.db.transactions, 1)
        self.assertEqual(self.db.rows, original)

    def test_source_hidden_changed_digest_or_missing_exact_inventory_never_returns_link(self):
        path = ("expertV2PublicMedia", PUBLICATION)
        original = dict(self.db.rows[path])
        for altered in ({"status": "hidden"}, {"publicationVisibility": "hidden"}, {"sha256": "f" * 64}):
            with self.subTest(altered=altered):
                self.db.rows[path] = original | altered
                with self.assertRaises(guest.Unavailable):
                    self.resolve()
        self.db.rows[path] = original
        with self.assertRaises(guest.Unavailable):
            self.resolve("f" * 64)
        self.inventory = []
        with self.assertRaises(guest.Unavailable):
            self.resolve()
        self.inventory = [(PUBLICATION, "Different", VERSION, "f" * 64, MEDIA)]
        with self.assertRaises(guest.Unavailable):
            self.resolve()

    def test_missing_enrollment_reverse_owner_or_generation_mismatch_and_hidden_owner_fail_closed(self):
        owner_path = _private_owner_path(UID, GENERATION)
        original = self.db.rows.pop(owner_path)
        with self.assertRaises(CreatorEnrollmentUnavailable):
            self.resolve()
        self.db.rows[owner_path] = original
        reverse = ("creatorPortfolioAliasEnrollments", ALIAS)
        self.db.rows[reverse] = {"uid": "NotOwner", "generation": GENERATION}
        with self.assertRaises(CreatorEnrollmentUnavailable):
            self.resolve()
        self.db.rows[reverse] = {"uid": UID, "generation": GENERATION + 1}
        with self.assertRaises(CreatorEnrollmentUnavailable):
            self.resolve()
        self.db.rows[reverse] = {"uid": UID, "generation": GENERATION}
        self.db.rows[("communityAccountVisibility", OWNER_KEY)] = {"state": "hidden"}
        with self.assertRaises(CreatorEnrollmentUnavailable):
            self.resolve()

    def test_route_disabled_by_default_and_exact_get_only_when_explicitly_enabled(self):
        path = guest.ROUTE_PREFIX + "source/expert/" + PUBLICATION + "/" + DIGEST
        env = {"PATH_INFO": path, "REQUEST_METHOD": "GET"}
        response = []
        def start(status, headers):
            response.append((status, dict(headers)))
        def body(app, request):
            return json.loads(b"".join(app(request, start)))
        def no_db():
            self.fail("Disabled alias resolver must not instantiate database")
        self.assertEqual(body(guest.make_creator_guest_wsgi(no_db), env), {"status": "not_found"})
        self.assertEqual(response[-1][0], "404 Not Found")
        app = guest.make_creator_guest_wsgi(lambda: self.db, enable_source_alias=True)
        expected = {"publicationId": PUBLICATION, "sha256": DIGEST,
                    "alias": ALIAS, "name": "@lunar_otter_1234"}
        with patch.object(guest, "read_expert_creator_source_alias", return_value=expected) as proof:
            self.assertEqual(body(app, env | {"REQUEST_METHOD": "POST"}), {"status": "not_found"})
            self.assertEqual(body(app, env | {"QUERY_STRING": "uid=FixtureOwner"}), {"status": "not_found"})
            proof.assert_not_called()
            self.assertEqual(body(app, env), expected)
            self.assertEqual(proof.call_args.args, (self.db, PUBLICATION, DIGEST))
            self.assertEqual(response[-1][0], "200 OK")
            self.assertEqual(response[-1][1]["Cache-Control"], "no-store")
