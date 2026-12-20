"""Synthetic real JWT signature verification plus zero-network lookup fixtures."""
from base64 import b64decode
from hashlib import sha256
from io import BytesIO
import json
import os
import time
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from cryptography.hazmat.primitives.asymmetric import rsa
import jwt

import regular_gallery_github_read as gate
import render_wsgi as render
from firestore_server import Document, Firestore, FirestoreError, Timestamp, decode_fields
from PIL import Image
from regular_firestore_contract import (
    VerifiedRegularOwner, observe_regular_first_publication,
    prepare_regular_first_writes, read_current_regular_catalog_assets, render_observed_regular, Unavailable,
)

STABLE = "a" * 64


class GithubRegularReadTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        cls.wrong = rsa.generate_private_key(public_exponent=65537, key_size=2048)

    def get_claims(self):
        now = int(time.time())
        return gate._REQUIRED | {"iss": gate.ISSUER, "aud": gate.AUDIENCE, "iat": now,
                                 "nbf": now - 1, "exp": now + 300}

    def invoke(self, claims, *, key=None, request=None, enabled=True, proof=None):
        token = jwt.encode(claims, key or self.key, algorithm="RS256", headers={"kid": "fixture"})
        jwks = SimpleNamespace(get_signing_key=lambda kid: SimpleNamespace(key=self.key.public_key()))
        db = SimpleNamespace(prefix=gate.PREFIX)
        raw = json.dumps({"stableId": STABLE}).encode() if request is None else request
        env = {"PATH_INFO": gate.ROUTE, "REQUEST_METHOD": "POST", "CONTENT_TYPE": "application/json",
               "CONTENT_LENGTH": str(len(raw)), "wsgi.input": BytesIO(raw), "HTTP_AUTHORIZATION": "Bearer " + token}
        observed = []

        def start(status, headers):
            observed.append((status, dict(headers)))

        with patch.object(gate, "read_trusted_regular_stable_visibility",
                          return_value=proof if proof is not None else {"visibility": "retired"}) as reader:
            result = b"".join(gate._make_lookup(db, jwks, enabled=enabled)(env, start))
            return observed[0], json.loads(result), reader, db

    def test_only_exact_approved_workflow_can_read_one_sanitized_id(self):
        proof = {"visibility": "current", "pngSha256": "b" * 64, "profileSha256": "c" * 64}
        result, body, reader, db = self.invoke(self.get_claims(), proof=proof)
        self.assertEqual("200 OK", result[0])
        self.assertEqual("no-store", result[1]["Cache-Control"])
        self.assertEqual(proof, body)
        reader.assert_called_once_with(db, STABLE, enabled=True)
        self.assertNotIn(STABLE, str(body))

    def test_bad_signature_identity_and_expiry_make_zero_reads(self):
        good = self.get_claims()
        variants = [
            good | {"exp": good["iat"] - 1},
            good | {"aud": "different"},
            good | {"iss": "https://different.example"},
            good | {"repository_id": "1"},
            good | {"repository": "other/Pointify"},
            good | {"workflow_ref": gate.WORKFLOW.replace("community-gallery-hourly", "other")},
            good | {"ref": "refs/pull/42/merge"},
            good | {"event_name": "pull_request"},
            good | {"environment": "different-environment"},
            good | {"runner_environment": "self-hosted"},
        ]
        for claims, key in [(v, self.key) for v in variants] + [(good, self.wrong)]:
            result, _, reader, _ = self.invoke(claims, key=key)
            self.assertEqual("403 Forbidden", result[0])
            reader.assert_not_called()

    def test_default_off_bad_body_or_private_proof_do_not_export_anything(self):
        claims = self.get_claims()
        result, _, reader, _ = self.invoke(claims, enabled=False)
        self.assertEqual("404 Not Found", result[0])
        reader.assert_not_called()
        result, _, reader, _ = self.invoke(claims, request=b'{"stableId":"a","stableId":"b"}')
        self.assertEqual("400 Bad Request", result[0])
        reader.assert_not_called()
        result, body, _, _ = self.invoke(claims, proof={"visibility": "retired", "internal": "do-not-export"})
        self.assertEqual("503 Service Unavailable", result[0])
        self.assertEqual({"status": "unavailable"}, body)

    def test_exact_render_source_mount_activates_only_existing_preview_gate(self):
        token = jwt.encode(self.get_claims(), self.key, algorithm="RS256", headers={"kid": "fixture"})
        jwks = SimpleNamespace(get_signing_key=lambda kid: SimpleNamespace(key=self.key.public_key()))
        raw = json.dumps({"stableId": STABLE}).encode()
        self.assertEqual(gate.ROUTE, render.REGULAR_PROOF)

        def response(mount, path, auth=token):
            observed = []
            env = {"PATH_INFO": path, "REQUEST_METHOD": "POST", "CONTENT_TYPE": "application/json",
                   "CONTENT_LENGTH": str(len(raw)), "wsgi.input": BytesIO(raw), "HTTP_AUTHORIZATION": "Bearer " + auth}
            out = b"".join(mount(env, lambda status, headers: observed.append(status)))
            return observed[0], json.loads(out)

        with patch.dict(os.environ, {"POINTIFY_WORKER_ENABLED": "0"}), \
                patch.object(render, "staged_worker", return_value=lambda *_: []), \
                patch("preview_mount.adc_supplier", side_effect=AssertionError("no live ADC")), \
                patch.object(gate, "_FixedGithubKeys", return_value=jwks), \
                patch.object(gate, "read_trusted_regular_stable_visibility",
                             return_value={"visibility": "retired"}) as lookup:
            with patch.object(render, "enabled", return_value=False):
                self.assertEqual("404 Not Found", response(render.create_app(), gate.ROUTE)[0])
            lookup.assert_not_called()
            with patch.object(render, "enabled", return_value=True):
                app = render.create_app()
                self.assertEqual("403 Forbidden", response(app, gate.ROUTE, auth="invalid")[0])
                lookup.assert_not_called()
                self.assertEqual(("200 OK", {"visibility": "retired"}), response(app, gate.ROUTE))
                self.assertEqual("404 Not Found", response(app, gate.ROUTE + "/extra")[0])
            self.assertEqual(1, lookup.call_count)

    def test_mounted_asset_read_returns_exact_committed_bytes_and_never_on_retired(self):
        uid, nonce = "synthetic_owner", "d" * 64
        initial, committed, created = (
            "2026-01-01T00:00:01Z", "2026-01-01T00:00:02Z", "2026-01-01T00:00:00Z",
        )
        stamp = Timestamp(initial)
        design = ("designs", uid + "_1")
        head = {"schema": 1, "operationId": nonce, "committedAt": stamp}

        class Fixture:
            prefix = gate.PREFIX
            path = Firestore.path
            write = Firestore.write

            def __init__(self):
                self.rows = {
                    design: Document(initial, {
                        "ownerUid": uid, "slot": "1", "version": 1, "hasImage": False,
                        "status": "published", "publishedAt": stamp, "updatedAt": stamp,
                        "createdAt": Timestamp(created),
                        "pointer": {"shape": "Arrow", "fill": -1, "outline": -16777216,
                                    "size": 24, "stroke": 1, "opacity": .9, "x": .25, "y": .3},
                    }),
                    ("regularGalleryHeads", uid + "_1"): Document(initial, head),
                    ("regularGalleryOperations", nonce): Document(initial, head | {"designId": uid + "_1", "action": "publish"}),
                    ("communityAccountErasureAccountGenerations", uid): Document(initial, {"createdAtMs": 1_740_000_000_000}),
                    ("config", "community"): Document(initial, {"enabled": True, "publicReadEnabled": True, "writesEnabled": True}),
                }
                self.transactions = 0

            def read(self, tx, *paths, require_complete):
                assert tx == "fixture" and require_complete
                return [self.rows.get(path) for path in paths]

            def transact(self, callback, *, read_only):
                assert read_only is True
                self.transactions += 1
                out, writes = callback("fixture")
                assert writes == []
                return out

        db = Fixture()
        source = db.rows[design]

        def catalog(version=initial, published_at=initial):
            return read_current_regular_catalog_assets(
                db, "fixture", design[1], source_version=version, published_at=published_at,
            )

        with self.assertRaises(Unavailable):
            catalog()  # A public legacy row without a canonical binding cannot project.
        with self.assertRaises(Unavailable):
            catalog(published_at=None)

        actor = VerifiedRegularOwner(uid, 1_760_000_000, True)
        obs = observe_regular_first_publication(db, "fixture", actor, slot=1, candidate_nonce=nonce, enabled=True)
        buff = BytesIO()
        frame = Image.new("RGBA", (100, 100))
        frame.paste("white", (15, 12, 20, 26))
        frame.save(buff, format="PNG")
        expected_png = buff.getvalue()
        prepared = render_observed_regular(obs, render_png=lambda *_, **__: expected_png, enabled=True)
        writes = prepare_regular_first_writes(db, "fixture", actor, prepared, slot=1, candidate_nonce=nonce,
                                             stable_slot_candidate=STABLE, enabled=True)
        self.assertEqual(6, len(writes))
        for write in writes:
            self.assertEqual({"exists": False}, write["currentDocument"])
            doc = write["update"]
            canonical = tuple(doc["name"].split("/documents/", 1)[1].split("/", 1))
            db.rows[canonical] = Document(committed, decode_fields(doc["fields"]))
        sidecar, = (doc for path, doc in db.rows.items() if path[0] == "regularGalleryCanonicalProfile")
        expected_profile = sidecar.fields["profile"]
        snapshot = catalog()
        self.assertEqual((expected_png, expected_profile), (snapshot["png"], snapshot["profile"]))
        self.assertNotIn("stableId", snapshot)
        self.assertEqual(0, db.transactions)
        for version, published in ((committed, initial), (initial, committed)):
            with self.assertRaises(Unavailable):
                catalog(version, published)

        sidecar_path = next(path for path in db.rows if path[0] == "regularGalleryCanonicalProfile")
        del db.rows[sidecar_path]
        with self.assertRaises(Unavailable):
            catalog()
        db.rows[sidecar_path] = sidecar

        jwks = SimpleNamespace(get_signing_key=lambda kid: SimpleNamespace(key=self.key.public_key()))
        gate_wsgi = gate._make_lookup(db, jwks, enabled=True)
        self.assertEqual(gate.ASSETS_ROUTE, render.REGULAR_ASSETS)
        wsgi = render.create_render_wsgi(lambda *_: [], regular_proof=gate_wsgi)

        def request(path, jwt_key=None):
            raw = json.dumps({"stableId": STABLE}).encode()
            token = jwt.encode(self.get_claims(), jwt_key or self.key, algorithm="RS256", headers={"kid": "fixture"})
            result = []
            response = b"".join(wsgi({
                "PATH_INFO": path, "REQUEST_METHOD": "POST", "CONTENT_TYPE": "application/json",
                "CONTENT_LENGTH": str(len(raw)), "HTTP_AUTHORIZATION": "Bearer " + token,
                "wsgi.input": BytesIO(raw),
            }, lambda status, headers: result.append(status)))
            self.assertNotIn(STABLE, response.decode())
            return result[0], json.loads(response)

        status, _ = request(gate.ASSETS_ROUTE, self.wrong)
        self.assertEqual(("403 Forbidden", 0), (status, db.transactions))
        status, saved = request(gate.ASSETS_ROUTE)
        self.assertEqual(("200 OK", 1), (status, db.transactions))
        self.assertEqual(expected_png, b64decode(saved.pop("pngBase64"), validate=True))
        self.assertEqual(expected_profile, b64decode(saved.pop("profileBase64"), validate=True))
        self.assertEqual(sha256(expected_png).hexdigest(), saved["pngSha256"])
        self.assertEqual(sha256(expected_profile).hexdigest(), saved["profileSha256"])
        desc = saved.pop("descriptor")
        self.assertEqual(desc["publishedAt"], "2026-01-01T00:00:01.000000000Z")
        self.assertEqual(desc["caption"], "Vector")
        self.assertEqual(desc["kind"], "vector")
        self.assertRegex(desc["stem"], r"^cursor-[a-f0-9]{64}$")
        self.assertNotIn("creatorAlias", desc)
        self.assertEqual(("200 OK", saved), request(gate.ROUTE))

        verified_alias = "a" * 32
        handle = "cosmic_otter_1234"
        items = ["9" * 32]
        current_config = db.rows[("config", "community")]
        db.rows[("config", "community")] = Document(initial, current_config.fields | {"publicCreatorSplitEnabled": True})
        db.rows[("publicCreatorIndexBindings", verified_alias)] = Document(initial, {
            "schema": 1, "uid": uid, "generation": 1_740_000_000_000,
            "vectorMarker": False, "ownerMarker": False, "items": items,
        })
        db.rows[("publicCreatorProfiles", verified_alias)] = Document(initial, {
            "alias": verified_alias, "name": "@" + handle, "items": items,
        })
        db.rows[("profiles", uid)] = Document(initial, {"handle": handle, "displayName": handle})
        wsgi = render.create_render_wsgi(lambda *_: [], regular_proof=gate._make_lookup(
            db, jwks, enabled=True, reviewed_alias_for=lambda requested: verified_alias if requested == STABLE else None,
        ))
        self.assertEqual(desc | {"creatorAlias": verified_alias}, request(gate.ASSETS_ROUTE)[1]["descriptor"])
        hidden = "2026-01-01T00:00:03Z"
        db.rows[design] = Document(hidden, source.fields | {
            "status": "hidden", "updatedAt": Timestamp(hidden),
            "ownerManualHide": {"prior": "published", "generationMs": None,
                                "incarnation": Timestamp(created), "hiddenAt": Timestamp(hidden)},
        })
        self.assertEqual(("200 OK", {"visibility": "retired"}), request(gate.ASSETS_ROUTE))
        with self.assertRaises(Unavailable):
            catalog(hidden)
        restored = "2026-01-01T00:00:04Z"
        db.rows[design] = Document(restored, source.fields | {"updatedAt": Timestamp(restored)})
        self.assertEqual(snapshot, catalog(restored))
        with self.assertRaises(Unavailable):
            catalog()

    def test_transport_drops_invalid_or_private_descriptor_instead_of_widening_schema(self):
        png, profile = b"fixture bytes", b"fixture profile"
        record = {"visibility": "current", "png": png, "profile": profile,
                  "pngSha256": sha256(png).hexdigest(), "profileSha256": sha256(profile).hexdigest()}
        public = {"kind": "vector", "publishedAt": "2026-01-01T00:00:01.000000000Z",
                  "caption": "Vector", "stem": "cursor-" + "d" * 64}
        for bad in ({"uid": "do not export"}, {"caption": "private title"},
                    {"publishedAt": "unknown"}, {"creatorAlias": "not-reviewed-format"}):
            with self.assertRaises(ValueError):
                gate._asset_reply(record | {"descriptor": public | bad})
        with self.assertRaises(ValueError):
            gate._asset_reply({"visibility": "retired", "descriptor": public})
        self.assertEqual({"visibility": "retired"}, gate._asset_reply({"visibility": "retired"}))

    def test_access_scoped_transport_stops_expired_or_mutating_requests_before_credentials(self):
        def token():
            self.fail("no credentials expected for rejected transition")

        future = Firestore("pointify-community-preview", oauth_token=token, read_deadline=time.monotonic() + 8)
        with self.assertRaisesRegex(FirestoreError, "READ_SCOPE"):
            future.request("POST", ":commit", {"transaction": "fixture", "writes": []})
        expired = Firestore("pointify-community-preview", oauth_token=token, read_deadline=time.monotonic() - 1)
        with self.assertRaisesRegex(FirestoreError, "DEADLINE_EXCEEDED"):
            expired.request("POST", ":beginTransaction", {"options": {"readOnly": {}}})
