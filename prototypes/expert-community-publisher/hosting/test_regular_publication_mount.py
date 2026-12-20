"""Synthetic Render mount and actual Firestore wire-shape rehearsal; no network."""
from contextlib import nullcontext
from dataclasses import replace
from hashlib import sha256
from io import BytesIO
import json
import os
from pathlib import Path
import re
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from PIL import Image

from expert_media_ingest import MAX_BYTES
from firebase_gallery_vector import Unavailable
from firestore_server import Document, Firestore, Timestamp, decode_fields, native_erasure_operation_path
from preview_mount import PROJECT, make_client_wsgi
from regular_firestore_contract import read_trusted_regular_public_descriptor
from regular_firestore_contract import read_trusted_regular_stable_assets, read_trusted_regular_stable_visibility
from regular_publication_mount import _bounded_child, staged_renderer
from render_wsgi import create_render_wsgi

CREATED = "2026-12-20T00:00:00.012345678Z"
INCARNATION = "1797724800:12345678"
SOURCE = "2026-12-20T00:00:00.123Z"
COMMIT = "2026-12-20T00:00:00.124Z"
NONCE = "a" * 64
UID = "synthetic_owner"
PATH = "/api/expert/v2/regular/slots/1/finalize"
STAGED = object()
PACKAGED_FIXTURE = "POINTIFY_TEST_STAGED_REGULAR_PNG"


def png_fixture(_record, *, trusted_revision):
    assert len(trusted_revision) == 64
    image = Image.new("RGBA", (100, 100))
    image.paste("white", (15, 12, 20, 26))
    stream = BytesIO()
    image.save(stream, format="PNG")
    return stream.getvalue()


class FixtureFirestore:
    prefix = f"projects/{PROJECT}/databases/(default)/documents"
    path = Firestore.path
    write = Firestore.write

    def __init__(self):
        stamp = Timestamp(SOURCE)
        head = {"schema": 1, "operationId": NONCE, "committedAt": stamp}
        self.design = ("designs", UID + "_1")
        self.records = {
            ("regularGalleryHeads", UID + "_1"): Document(SOURCE, head),
            ("regularGalleryOperations", NONCE): Document(SOURCE, head | {"designId": UID + "_1", "action": "publish"}),
            ("communityAccountErasureAccountGenerations", UID): Document(SOURCE, {"createdAtMs": 1_740_000_000_000}),
            ("config", "community"): Document(SOURCE, {"enabled": True, "publicReadEnabled": True, "writesEnabled": True}),
            self.design: Document(SOURCE, {
                "ownerUid": UID, "slot": "1", "status": "published", "version": 1, "hasImage": False,
                "publishedAt": stamp, "updatedAt": stamp, "createdAt": Timestamp(CREATED),
                "pointer": {"shape": "Arrow", "fill": -1, "outline": -16777216, "size": 24,
                            "stroke": 1, "opacity": .9, "x": .25, "y": .3},
            }),
        }
        self.transactions = []
        self.commits = []

    def read(self, tx, *paths, require_complete):
        assert tx == self.transactions[-1] and require_complete
        return [self.records.get(path) for path in paths]

    def transact(self, callback, *, read_only=False):
        tx = "synthetic-read" if read_only else "synthetic-write"
        self.transactions.append(tx)
        result, writes = callback(tx)
        if writes:
            assert not read_only and len(writes) in (1, 6)
            for write in writes:
                name = write["update"]["name"].split("/documents/", 1)[1]
                key = tuple(name.split("/", 1))
                existing = self.records.get(key)
                expected = {"exists": False} if existing is None else {"updateTime": existing.version}
                assert write["currentDocument"] == expected
                commit = COMMIT if len(writes) == 6 else f"2026-12-20T00:00:01.{len(self.commits):03}Z"
                self.records[key] = Document(commit, decode_fields(write["update"]["fields"]))
            self.commits.append(writes)
        return result


class RegularRenderMountTests(unittest.TestCase):
    def request(self, db, *, on=True, renderer=png_fixture, method="POST", claims=None,
                authorization="Bearer fake-id", body=None, role="backup", path=PATH):
        fixture_claims = {"sub": UID, "auth_time": 1_760_000_000, "email_verified": True}
        modules = {
            "pointify_recipe_worker": SimpleNamespace(PreviewFirestore=lambda _: object(), create_wsgi=None),
            "protected_primary": SimpleNamespace(preview_primary_bridge=None),
            "publication_gateway": SimpleNamespace(make_publication_wsgi=lambda *args, **kw: self.expert),
            "trusted_dispatch": SimpleNamespace(DISPATCH=re.compile(r"unused"), make_dispatch_wsgi=None),
        }
        env = {"POINTIFY_V2_PUBLICATION_API": "1", "GOOGLE_CLOUD_PROJECT": PROJECT,
               "POINTIFY_REGULAR_FINALIZE_ENABLED": "1" if on else "0",
               "FIRESTORE_EMULATOR_HOST": "", "FIREBASE_AUTH_EMULATOR_HOST": ""}
        render_override = (
            nullcontext() if renderer is STAGED
            else patch("regular_publication_mount.staged_renderer", return_value=renderer)
        )
        with (patch.dict(os.environ, env), patch.dict("sys.modules", modules),
              patch("firestore_server.Firestore", return_value=db),
              patch("preview_mount.preview_claims", return_value=fixture_claims if claims is None else claims),
              render_override):
            app = create_render_wsgi(self.expert, make_client_wsgi(lambda: "no-token", role))
            data = json.dumps({"candidateNonce": NONCE}).encode() if body is None else body
            headers = {}
            wire = b"".join(app({
                "PATH_INFO": path, "REQUEST_METHOD": method, "CONTENT_LENGTH": str(len(data)),
                "CONTENT_TYPE": "application/json", "HTTP_AUTHORIZATION": authorization, "wsgi.input": BytesIO(data),
            }, lambda status, _: headers.update(status=status)))
            return headers["status"], wire

    def expert(self, *args):
        self.fail("Regular input was forwarded to the Expert worker")

    def test_gated_default_off_wrong_role_and_unqualified_dependencies(self):
        for options in ({"on": False}, {"role": "primary"}, {"renderer": None}):
            db = FixtureFirestore()
            self.assertEqual(self.request(db, **options)[0], "404 Not Found")
            self.assertEqual(db.transactions, [])

    def test_exact_first_commit_and_retry_do_not_publish_the_marker_twice(self):
        db = FixtureFirestore()
        marker = db.records[db.design]
        for _ in range(2):
            self.assertEqual(self.request(db), ("200 OK", b'{"status":"ready"}'))
        self.assertEqual(len(db.commits), 1)
        self.assertIs(db.records[db.design], marker)
        self.assertTrue(all(NONCE not in w["update"]["name"] for w in db.commits[0]))

    def test_rejects_unverified_owner_and_noncanonical_framing_before_reads(self):
        for code, options in (("403", {"claims": {"sub": UID, "auth_time": 1_760_000_000,
                                                 "email_verified": False}}),
                              ("401", {"authorization": ""}), ("405", {"method": "GET"}),
                              ("400", {"body": b'{"candidateNonce":"bad","candidateNonce":"bad"}'}),
                              ("400", {"body": b"x" * 193})):
            db = FixtureFirestore()
            self.assertTrue(self.request(db, **options)[0].startswith(code))
            self.assertEqual(db.transactions, [])

    def test_hidden_deleted_or_erased_before_final_transaction_creates_nothing(self):
        for state in ("hidden", "deleted", "erased"):
            db = FixtureFirestore()

            def transition(record, *, trusted_revision):
                if state == "hidden":
                    prior = db.records[db.design]
                    db.records[db.design] = replace(prior, fields=prior.fields | {"status": state})
                elif state == "deleted":
                    db.records.pop(db.design)
                else:
                    parent, key = native_erasure_operation_path(UID)
                    db.records[(parent, key.upper())] = Document(COMMIT, {"state": "pending"})
                return png_fixture(record, trusted_revision=trusted_revision)

            with self.subTest(state=state):
                self.assertEqual(self.request(db, renderer=transition), ("409 Conflict", b'{"status":"not_ready"}'))
                self.assertEqual(db.commits, [])
                self.assertFalse(any(path[0] == "regularGalleryCurrent" for path in db.records))

    @unittest.skipUnless(os.environ.get(PACKAGED_FIXTURE) == "1", "requires qualified Bookworm bundle")
    def test_enabled_mount_uses_locked_renderer_and_rejects_hide_during_render(self):
        db = FixtureFirestore()
        # No renderer stub in this request: mounted code discovers the real bundle and starts its child.
        self.assertEqual(self.request(db, renderer=STAGED), ("200 OK", b'{"status":"ready"}'))
        self.assertEqual(self.request(db, renderer=STAGED), ("200 OK", b'{"status":"ready"}'))
        self.assertEqual(len(db.commits), 1)
        sidecar, = (v.fields for k, v in db.records.items() if k[0] == "regularGalleryCanonicalPng")
        png = sidecar["png"]
        self.assertEqual(sha256(png).hexdigest(), sidecar["pngSha256"])
        with Image.open(BytesIO(png), formats=("PNG",)) as image:
            rgba = image.convert("RGBA")
            self.assertEqual(rgba.size, (100, 100))
            self.assertIsNotNone(rgba.getbbox())
            self.assertEqual(sha256(rgba.tobytes()).hexdigest(), sidecar["pixelSha256"])

        pending = FixtureFirestore()
        real_renderer = staged_renderer(os.environ["POINTIFY_RENDER_REGULAR_PNG_CAIRO_SHA256"])
        self.assertIsNotNone(real_renderer)

        def hide_after_render(record, *, trusted_revision):
            result = real_renderer(record, trusted_revision=trusted_revision)
            before = pending.records[pending.design]
            pending.records[pending.design] = Document(
                COMMIT, before.fields | {"status": "hidden", "updatedAt": Timestamp(COMMIT)},
            )
            return result

        self.assertEqual(self.request(pending, renderer=hide_after_render)[0], "409 Conflict")
        self.assertEqual(pending.commits, [])
        self.assertFalse(any(k[0] == "regularGalleryCurrent" for k in pending.records))

    @unittest.skipUnless(os.environ.get(PACKAGED_FIXTURE) == "1", "requires qualified Bookworm bundle")
    def test_enabled_mount_never_rebinds_private_stable_slot_across_generations(self):
        db = FixtureFirestore()
        self.assertEqual(self.request(db, renderer=STAGED), ("200 OK", b'{"status":"ready"}'))
        key, = (path for path in db.records if path[0] == "regularGalleryStableSlots")
        first = db.records[key]
        self.assertRegex(first.fields["stableId"], r"^[0-9a-f]{64}$")
        self.assertEqual(first.fields["designId"], UID + "_1")
        self.assertNotIn(UID, key[1])
        self.assertEqual(self.request(db, renderer=STAGED), ("200 OK", b'{"status":"ready"}'))
        self.assertIs(db.records[key], first)

        generation = ("communityAccountErasureAccountGenerations", UID)
        db.records[generation] = Document(COMMIT, {"createdAtMs": first.fields["authGeneration"] + 1})
        self.assertEqual(self.request(db, renderer=STAGED), ("409 Conflict", b'{"status":"not_ready"}'))
        self.assertIs(db.records[key], first)
        self.assertEqual(len(db.commits), 1)
        self.assertEqual(len([path for path in db.records if path[0] == "regularGalleryCanonicalPng"]), 1)

    def test_leftover_publication_cannot_mint_first_binding_for_new_generation(self):
        db = FixtureFirestore()
        db.records[("communityAccountErasureAccountGenerations", UID)] = Document(
            COMMIT, {"createdAtMs": 1797724800124},
        )
        claims = {"sub": UID, "auth_time": 1797724801, "email_verified": True}
        self.assertEqual(self.request(db, claims=claims), ("409 Conflict", b'{"status":"not_ready"}'))
        self.assertEqual(db.commits, [])
        self.assertFalse(any(path[0] == "regularGalleryStableSlots" for path in db.records))

    def test_reconcile_publishes_only_opaque_proof_and_retires_then_restores_by_cas(self):
        db = FixtureFirestore()
        self.assertEqual(self.request(db), ("200 OK", b'{"status":"ready"}'))
        path = PATH.replace("/finalize", "/reconcile")
        payload = json.dumps({"incarnation": INCARNATION}).encode()
        call = lambda **options: self.request(db, body=payload, path=path, **options)
        self.assertEqual(call(on=False)[0], "404 Not Found")
        self.assertEqual(call(role="primary")[0], "404 Not Found")
        self.assertEqual(call(authorization="")[0], "401 Unauthorized")
        self.assertEqual(call(), ("200 OK", b'{"status":"reconciled"}'))
        key, = (path for path in db.records if path[0] == "regularGalleryStableVisibility")
        first = db.records[key]
        self.assertEqual(set(first.fields), {"stableId", "revision", "visibility", "pngSha256", "profileSha256"})
        self.assertEqual(first.fields["revision"], 1)
        self.assertEqual(first.fields["visibility"], "current")
        marker = db.records[db.design]
        hidden_at = "2026-12-20T00:00:02Z"
        db.records[db.design] = Document(hidden_at, marker.fields | {
            "status": "hidden", "updatedAt": Timestamp(hidden_at),
            "ownerManualHide": {"prior": "published", "generationMs": None,
                                "incarnation": Timestamp(CREATED), "hiddenAt": Timestamp(hidden_at)},
        })
        self.assertEqual(call()[0], "200 OK")
        retired = db.records[key]
        self.assertEqual(retired.fields, {"stableId": key[1], "revision": 2, "visibility": "retired"})
        self.assertEqual(call()[0], "200 OK")
        self.assertIs(db.records[key], retired)

        restore = "2026-12-20T00:00:03Z"
        changed = marker.fields | {"updatedAt": Timestamp(restore)}
        db.records[db.design] = Document(restore, changed | {"pointer": changed["pointer"] | {"size": 25}})
        self.assertEqual(call()[0], "409 Conflict")
        self.assertIs(db.records[key], retired)
        db.records[db.design] = Document(restore, changed)
        self.assertEqual(call()[0], "200 OK")
        self.assertEqual(db.records[key].fields, first.fields | {"revision": 3})
        self.assertEqual(call()[0], "200 OK")
        self.assertEqual(len(db.commits), 4)

        parent, erasure = native_erasure_operation_path(UID)
        db.records[(parent, erasure.upper())] = Document(restore, {"state": "pending"})
        self.assertEqual(call()[0], "409 Conflict")
        self.assertEqual(len(db.commits), 4)

    def test_internal_stable_reader_ignores_stale_cached_current_and_rejects_bad_reverse_and_erasure(self):
        db = FixtureFirestore()
        self.assertEqual(self.request(db), ("200 OK", b'{"status":"ready"}'))
        reverse, = (k for k in db.records if k[0] == "regularGalleryStableReverse")
        stable_id = reverse[1]
        binding = db.records[reverse]
        path = PATH.replace("/finalize", "/reconcile")
        payload = json.dumps({"incarnation": INCARNATION}).encode()
        self.assertEqual(self.request(db, path=path, body=payload)[0], "200 OK")
        cached, = (v for k, v in db.records.items() if k[0] == "regularGalleryStableVisibility")
        self.assertEqual(cached.fields["visibility"], "current")
        with self.assertRaises(Unavailable):
            read_trusted_regular_stable_visibility(db, stable_id)
        observed = read_trusted_regular_stable_visibility(db, stable_id, enabled=True)
        self.assertEqual(set(observed), {"visibility", "pngSha256", "profileSha256"})
        self.assertEqual(observed["visibility"], "current")
        self.assertEqual(observed["pngSha256"], cached.fields["pngSha256"])
        self.assertEqual(observed["profileSha256"], cached.fields["profileSha256"])

        marker = db.records[db.design]
        hidden_at = "2026-12-20T00:00:02Z"
        db.records[db.design] = Document(hidden_at, marker.fields | {
            "status": "hidden", "updatedAt": Timestamp(hidden_at),
            "ownerManualHide": {"prior": "published", "generationMs": None,
                                "incarnation": Timestamp(CREATED), "hiddenAt": Timestamp(hidden_at)},
        })
        self.assertEqual(read_trusted_regular_stable_visibility(db, stable_id, enabled=True),
                         {"visibility": "retired"})
        current, = (v for k, v in db.records.items() if k[0] == "regularGalleryStableVisibility")
        self.assertIs(current, cached)
        self.assertEqual(len(db.commits), 2)

        db.records[reverse] = Document(hidden_at, binding.fields)
        with self.assertRaises(Unavailable):
            read_trusted_regular_stable_visibility(db, stable_id, enabled=True)
        db.records[reverse] = binding
        with self.assertRaises(Unavailable):
            read_trusted_regular_stable_visibility(db, "0" * 64, enabled=True)
        parent, erase = native_erasure_operation_path(UID)
        db.records[(parent, erase.upper())] = Document(hidden_at, {"state": "pending"})
        with self.assertRaises(Unavailable):
            read_trusted_regular_stable_visibility(db, stable_id, enabled=True)

    def test_authoritative_assets_are_exact_saved_bytes_and_legacy_proof_is_unchanged(self):
        db = FixtureFirestore()
        self.assertEqual(self.request(db), ("200 OK", b'{"status":"ready"}'))
        reverse, = (key for key in db.records if key[0] == "regularGalleryStableReverse")
        stable = reverse[1]
        png, = (row for key, row in db.records.items() if key[0] == "regularGalleryCanonicalPng")
        key, = (key for key in db.records if key[0] == "regularGalleryCanonicalProfile")
        profile = db.records[key]
        self.assertEqual(png.version, profile.version)
        assets = read_trusted_regular_stable_assets(db, stable, enabled=True)
        self.assertEqual(set(assets), {"visibility", "pngSha256", "profileSha256", "png", "profile"})
        self.assertIs(assets["png"], png.fields["png"])
        self.assertIs(assets["profile"], profile.fields["profile"])
        self.assertEqual(sha256(assets["png"]).hexdigest(), assets["pngSha256"])
        self.assertEqual(sha256(assets["profile"]).hexdigest(), assets["profileSha256"])
        self.assertEqual(json.loads(assets["profile"])["format"], "pointify-profile")

        # Firestore map order is not provenance; identical vector values produce the same exact sidecar.
        marker = db.records[db.design]
        reversed_pointer = dict(reversed(list(marker.fields["pointer"].items())))
        db.records[db.design] = Document(marker.version, marker.fields | {"pointer": reversed_pointer})
        self.assertEqual(read_trusted_regular_stable_assets(db, stable, enabled=True), assets)

        db.records[key] = Document(profile.version, profile.fields | {"profile": b"new bytes"})
        with self.assertRaises(Unavailable):
            read_trusted_regular_stable_assets(db, stable, enabled=True)
        db.records.pop(key)
        with self.assertRaises(Unavailable):
            read_trusted_regular_stable_assets(db, stable, enabled=True)
        proof = read_trusted_regular_stable_visibility(db, stable, enabled=True)
        self.assertEqual(proof, {k: v for k, v in assets.items() if k not in ("png", "profile")})
        self.assertEqual(self.request(db), ("200 OK", b'{"status":"ready"}'))
        self.assertNotIn(key, db.records)
        self.assertEqual(len(db.commits), 1)

        hidden_at = "2026-12-20T00:00:02Z"
        db.records[db.design] = Document(hidden_at, marker.fields | {
            "status": "hidden", "updatedAt": Timestamp(hidden_at),
            "ownerManualHide": {"prior": "published", "generationMs": None,
                                "incarnation": Timestamp(CREATED), "hiddenAt": Timestamp(hidden_at)},
        })
        self.assertEqual(read_trusted_regular_stable_assets(db, stable, enabled=True), {"visibility": "retired"})
        parent, erase = native_erasure_operation_path(UID)
        db.records[(parent, erase.upper())] = Document(hidden_at, {"state": "pending"})
        with self.assertRaises(Unavailable):
            read_trusted_regular_stable_assets(db, stable, enabled=True)

    def test_descriptor_uses_first_attested_date_and_only_verified_creator_hint(self):
        db = FixtureFirestore()
        self.assertEqual(self.request(db), ("200 OK", b'{"status":"ready"}'))
        reverse, = (key for key in db.records if key[0] == "regularGalleryStableReverse")
        stable = reverse[1]
        marker = db.records[db.design]
        restored = "2026-12-20T00:00:03Z"
        db.records[db.design] = Document(restored, marker.fields | {
            "updatedAt": Timestamp(restored), "title": "private title", "description": "private description",
        })
        plain = read_trusted_regular_public_descriptor(db, stable, enabled=True)
        desc = plain["descriptor"]
        self.assertEqual(set(desc), {"kind", "stem", "publishedAt", "caption"})
        self.assertEqual(desc["kind"], "vector")
        self.assertEqual(desc["caption"], "Vector")
        self.assertEqual(desc["publishedAt"], "2026-12-20T00:00:00.123000000Z")
        self.assertRegex(desc["stem"], r"^cursor-[0-9a-f]{64}$")
        self.assertNotIn(stable, desc["stem"])
        self.assertNotIn("descriptor", read_trusted_regular_stable_visibility(db, stable, enabled=True))

        alias = "5" * 32
        config = db.records[("config", "community")]
        db.records[("config", "community")] = Document(
            restored, config.fields | {"publicCreatorSplitEnabled": True},
        )
        birth = db.records[("communityAccountErasureAccountGenerations", UID)].fields["createdAtMs"]
        handle = "cosmic_otter_1234"
        items = ["6" * 32]
        binding = {"schema": 1, "uid": UID, "generation": birth, "vectorMarker": False,
                   "ownerMarker": False, "items": items}
        db.records[("publicCreatorIndexBindings", alias)] = Document(restored, binding)
        db.records[("publicCreatorProfiles", alias)] = Document(restored, {
            "alias": alias, "name": "@" + handle, "items": items,
        })
        db.records[("profiles", UID)] = Document(restored, {"handle": handle, "displayName": handle})
        self.assertEqual(read_trusted_regular_public_descriptor(db, stable, enabled=True), plain)
        verified = read_trusted_regular_public_descriptor(db, stable, creator_alias_hint=alias, enabled=True)
        self.assertEqual(verified["descriptor"], desc | {"creatorAlias": alias})
        for poison in ({"generation": birth + 1}, {"uid": "different_owner"}, {"vectorMarker": True}):
            db.records[("publicCreatorIndexBindings", alias)] = Document(restored, binding | poison)
            self.assertEqual(read_trusted_regular_public_descriptor(db, stable, creator_alias_hint=alias,
                                                                    enabled=True), plain)

        hidden = "2026-12-20T00:00:04Z"
        db.records[db.design] = Document(hidden, marker.fields | {
            "status": "hidden", "updatedAt": Timestamp(hidden),
            "ownerManualHide": {"prior": "published", "generationMs": None,
                                "incarnation": Timestamp(CREATED), "hiddenAt": Timestamp(hidden)},
        })
        self.assertEqual(read_trusted_regular_public_descriptor(db, stable, creator_alias_hint=alias, enabled=True),
                         {"visibility": "retired"})
        parent, erase = native_erasure_operation_path(UID)
        db.records[(parent, erase.upper())] = Document(hidden, {"state": "pending"})
        with self.assertRaises(Unavailable):
            read_trusted_regular_public_descriptor(db, stable, creator_alias_hint=alias, enabled=True)

    def test_isolated_process_output_limit(self):
        # Controlled test program is sent to the child stdin only. No bundle or network is needed.
        interpreter_fixture = Path("/dev/stdin")
        self.assertEqual(_bounded_child(interpreter_fixture, b'print("fixture", end="")', NONCE), b"fixture")
        too_large = f'import sys; sys.stdout.buffer.write(b"x" * {MAX_BYTES + 1})'.encode("ascii")
        with self.assertRaises(Unavailable):
            _bounded_child(interpreter_fixture, too_large, NONCE)


if __name__ == "__main__":
    unittest.main()
