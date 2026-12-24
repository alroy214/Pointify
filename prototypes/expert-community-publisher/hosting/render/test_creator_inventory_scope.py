"""Synthetic, network-free contract fixtures for the unmounted creator scope."""
from contextlib import contextmanager, ExitStack, nullcontext
from hashlib import sha256
from io import BytesIO
import json
from types import SimpleNamespace as NS
from unittest import TestCase, main
from unittest.mock import patch

import creator_inventory_scope as inventory

ALIAS = "a" * 32
PUBLIC = "b" * 32
REV = "c" * 64
DATE = "2026-01-01T00:00:00.000000000Z"
SCOPE = NS(alias=ALIAS, generation=1, uid="synthetic-owner", cursor_key=b"x"*32)


class FakeDB:
    prefix = inventory.PREFIX

    def __init__(self):
        self.transactions = []

    def transact(self, callback, *, read_only):
        if read_only is not True:
            raise AssertionError("write transaction")
        self.transactions.append(True)
        data, writes = callback("synthetic-read-tx")
        if writes != []:
            raise AssertionError("unexpected writes")
        return data


def candidate(kind="native-regular", published=DATE):
    return inventory._Candidate(kind, PUBLIC, "synthetic-private-source", DATE, published)


def asset():
    png, profile = b"synthetic-png", b"synthetic-profile"
    return {"visibility":"current", "descriptor":{"kind":"vector", "stem":"cursor-"+"e"*64,
             "publishedAt":DATE, "caption":"not exported"}, "png":png, "profile":profile,
            "pngSha256":sha256(png).hexdigest(), "profileSha256":sha256(profile).hexdigest()}


@contextmanager
def fixture(kind="native-regular", published=DATE, revision=REV):
    db, row = FakeDB(), candidate(kind, published)
    with ExitStack() as stack:
        stack.enter_context(patch.object(inventory, "_enumerate", return_value=(SCOPE, {PUBLIC:row}, revision, 1)))
        stack.enter_context(patch.object(inventory, "gallery_read_deadline", return_value=None))
        stack.enter_context(patch.object(inventory, "gallery_deadline_scope", side_effect=lambda _: nullcontext()))
        yield db, row


def selected(db, kind, revision=REV, **kwargs):
    return inventory.read_creator_inventory_scope(db, ALIAS, expected_revision=revision,
                   targets=({"type":kind, "publicId":PUBLIC},), **kwargs)


class CreatorInventoryScopeTest(TestCase):
    def test_discovery_is_partial_creator_scope_only_and_never_emits_private_identity(self):
        with fixture() as (db, _):
            result = inventory.read_creator_inventory_scope(db, ALIAS)
        self.assertEqual(result, {"schema":1, "kind":"creator-regular-candidate-scope", "creatorAlias":ALIAS,
                         "completeWithinRegular":True, "revision":REV, "unresolvedCount":1,
                         "rows":[{"type":"native-regular", "creatorAlias":ALIAS, "publicId":PUBLIC}]})
        self.assertEqual(db.transactions, [True])
        self.assertNotIn("synthetic", str(result))

    def test_native_exact_proof_checks_target_current_revision_and_bytes(self):
        with fixture() as (db, row), patch.object(inventory, "read_current_regular_catalog_assets", return_value=asset()) as read:
            proof = selected(db, "native-regular")
            read.assert_called_once_with(db, "synthetic-read-tx", row.internal_id,
                            source_version=row.version, published_at=row.published)
        self.assertEqual(db.transactions, [True])
        self.assertEqual(proof["kind"], "creator-regular-exact-proof-scope")
        self.assertEqual(proof["rows"][0]["status"], "verified")
        self.assertEqual(proof["rows"][0]["stem"], asset()["descriptor"]["stem"])
        self.assertEqual(proof["rows"][0]["pngSize"], len(asset()["png"]))
        self.assertNotIn("synthetic", str(proof))
        self.assertNotIn("title", str(proof))
        bad = asset()
        bad["png"] += b"changed"
        with fixture() as (db, _), patch.object(inventory, "read_current_regular_catalog_assets", return_value=bad):
            with self.assertRaises(inventory.Unavailable):
                selected(db, "native-regular")

    def test_partial_binding_has_no_native_or_legacy_classification(self):
        self.assertEqual(inventory._binding_kind(None, None), "legacy-regular")
        self.assertEqual(inventory._binding_kind(object(), object()), "native-regular")
        self.assertIsNone(inventory._binding_kind(object(), None))
        self.assertIsNone(inventory._binding_kind(None, object()))
        self.assertNotEqual(inventory._revision(SCOPE, [[PUBLIC,"native-regular",DATE]]),
                            inventory._revision(SCOPE, [[PUBLIC,"native-regular",DATE,"changed"]]))

    def test_changed_revision_wrong_type_duplicate_and_private_selector_fail(self):
        with fixture(revision="0"*64) as (db, _):
            with self.assertRaises(inventory.Unavailable):
                selected(db, "native-regular")
        with fixture() as (db, _):
            for targets in (({"type":"expert", "publicId":PUBLIC},),
                            ({"type":"native-regular", "publicId":PUBLIC}, {"type":"native-regular", "publicId":PUBLIC}),
                            ({"type":"native-regular", "publicId":PUBLIC, "sourceId":"private"},),
                            ({"type":"native-regular", "publicId":PUBLIC}, {"type":"expert", "publicId":"f"*32})):
                with self.assertRaises(inventory.Unavailable):
                    inventory.read_creator_inventory_scope(db, ALIAS, expected_revision=REV, targets=targets)

    def test_expert_target_is_outside_regular_scope_and_never_queries(self):
        with fixture() as (db, _):
            with self.assertRaises(inventory.Unavailable):
                selected(db, "expert")
            self.assertEqual(db.transactions, [])

    def test_legacy_before_exact_sidecar_and_after_guest_required(self):
        stored = asset()
        witness = NS(profile=stored["profile"], profile_sha256=stored["profileSha256"])
        source = NS(version=DATE, published_at=DATE)
        with fixture("legacy-regular") as (db, row), ExitStack() as st:
            pre = st.enter_context(patch.object(inventory, "read_public_legacy_vector", return_value={"synthetic":"guest"}))
            st.enter_context(patch.object(inventory, "_capture_tx_source", return_value=source))
            def checked(_db, tx, passed_source, *, guest_read):
                self.assertIs(passed_source, source)
                self.assertEqual(guest_read(row.internal_id), {"synthetic":"guest"})
                return witness
            st.enter_context(patch.object(inventory, "read_legacy_public_regular_witness", side_effect=checked))
            st.enter_context(patch.object(inventory, "read_legacy_assets", return_value=stored))
            post = st.enter_context(patch.object(inventory, "verify_legacy_public_guest", return_value=witness))
            result = selected(db, "legacy-regular")
            pre.assert_called_once_with(row.internal_id)
            post.assert_called_once_with(source)
            self.assertEqual(result["rows"][0]["status"], "verified")
            post.return_value = object()
            with self.assertRaises(inventory.Unavailable):
                selected(db, "legacy-regular")

    def test_protected_route_default_off_actor_gate_and_exact_alias_before_db(self):
        def response(app, data, *, alias=ALIAS, path=inventory.ROUTE):
            body = json.dumps(data).encode("ascii")
            status = []
            env = {"PATH_INFO":path,"REQUEST_METHOD":"POST","CONTENT_TYPE":"application/json",
                   "CONTENT_LENGTH":str(len(body)), "wsgi.input":BytesIO(body), "HTTP_AUTHORIZATION":"Bearer synthetic"}
            payload = b"".join(app(env, lambda code, headers: status.append(code)))
            return status[0], json.loads(payload)
        valid = {"schema":1,"creatorAlias":ALIAS,"expectedRevision":None,"targets":[]}
        def no_db():
            raise AssertionError("DB before authorization")
        with patch("regular_gallery_github_read._verify", return_value=False) as verify:
            app = inventory._make_inventory(no_db, object(), enabled=False, reviewed_alias=ALIAS)
            self.assertTrue(response(app, valid)[0].startswith("404"))
            verify.assert_not_called()
            app = inventory._make_inventory(no_db, object(), enabled=True, reviewed_alias=ALIAS)
            self.assertTrue(response(app, valid)[0].startswith("403"))
            self.assertIn("actor_id", verify.call_args.kwargs["required"])
        with patch("regular_gallery_github_read._verify", return_value=True):
            app = inventory._make_inventory(no_db, object(), enabled=True, reviewed_alias=ALIAS)
            wrong = dict(valid, creatorAlias="f"*32)
            self.assertTrue(response(app, wrong)[0].startswith("400"))
            expert = dict(valid, expectedRevision=REV, targets=[{"type":"expert","publicId":PUBLIC}])
            self.assertTrue(response(app, expert)[0].startswith("400"))
        with fixture() as (db, _), patch("regular_gallery_github_read._verify", return_value=True):
            app = inventory._make_inventory(lambda: db, object(), enabled=True, reviewed_alias=ALIAS)
            status, report = response(app, valid)
            self.assertTrue(status.startswith("200"))
            self.assertTrue(report["completeWithinRegular"])
            self.assertNotIn("completeWithinCreator", report)


if __name__ == "__main__":
    main()
