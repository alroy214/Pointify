"""Synthetic, network-free contract fixtures for the unmounted creator scope."""
from base64 import b64decode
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
SCOPE = NS(alias=ALIAS, generation=1, uid="synthetic-owner", cursor_key=b"x"*32, public_name="@lunar_otter_1234")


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


    def test_historical_diagnostic_exact_protected_target_only_and_response_unchanged(self):
        alias, public, source = (inventory.HISTORICAL_DIAGNOSTIC_ALIAS,
                                 inventory.HISTORICAL_DIAGNOSTIC_PUBLIC_ID,
                                 inventory.HISTORICAL_DIAGNOSTIC_SOURCE)
        target = {"type": "native-regular", "publicId": public}
        request = {"schema": 1, "creatorAlias": alias, "expectedRevision": REV, "targets": [target]}
        report = {"schema": 1, "kind": "creator-regular-exact-proof-scope", "creatorAlias": alias,
                  "revision": REV, "rows": [target | {"status": "verified"}]}
        db = FakeDB()
        def response(enabled=True, diagnostic_source=source, authenticated=True, data=request, result=report):
            body = json.dumps(data).encode("ascii")
            status = []
            env = {"PATH_INFO": inventory.ROUTE, "REQUEST_METHOD": "POST", "CONTENT_TYPE": "application/json",
                   "CONTENT_LENGTH": str(len(body)), "wsgi.input": BytesIO(body), "HTTP_AUTHORIZATION": "Bearer synthetic"}
            with patch("regular_gallery_github_read._verify", return_value=authenticated), \
                 patch.object(inventory, "read_creator_inventory_scope", return_value=result) as ordinary, \
                 patch.object(inventory, "_run_historical_readonly_diagnostic", return_value=False) as probe:
                app = inventory._make_inventory(lambda: db, object(), enabled=enabled, reviewed_alias=alias,
                                                diagnostic_source=diagnostic_source)
                payload = json.loads(b"".join(app(env, lambda code, headers: status.append(code))))
                return status[0], payload, probe.call_count, ordinary.call_count
        self.assertEqual(response(), ("200 OK", report, 1, 1))
        self.assertEqual(response(diagnostic_source=None), ("200 OK", report, 0, 1))
        self.assertEqual(response(diagnostic_source="a"*40), ("200 OK", report, 0, 1))
        self.assertEqual(response(authenticated=False)[2:], (0, 0))
        self.assertEqual(response(enabled=False)[2:], (0, 0))
        self.assertEqual(response(data=request | {"creatorAlias": "f"*32})[2:], (0, 0))
        self.assertEqual(response(data=request | {"targets": [{"type": "legacy-regular", "publicId": public}]} )[2], 0)
        self.assertEqual(response(data=request | {"targets": [{"type": "native-regular", "publicId": "f"*32}]} )[2], 0)
        self.assertEqual(response(data=request | {"targets": [], "expectedRevision": None})[2], 0)
        self.assertEqual(response(result=report | {"rows": [target | {"status": "unresolved"}]} )[2], 0)
        self.assertEqual(db.transactions, [])

    def test_historical_binding_and_claim_read_use_exact_owner_and_shared_domain_key(self):
        from regular_downstream_outcome import COLLECTION, _key
        from regular_event_v2_adapter import PublicLocator
        stable, ident = "d"*64, SCOPE.uid + "_2"
        alias, public = inventory.HISTORICAL_DIAGNOSTIC_ALIAS, inventory.HISTORICAL_DIAGNOSTIC_PUBLIC_ID
        scope = NS(alias=alias, uid=SCOPE.uid, generation=1)
        event = {"schema": 2, "kind": "regular", "visibility": "current", "revision": 1,
                 "wake": PublicLocator(alias, public).wake(), "fence": "a"*64, "commitment": "b"*64}
        raw = json.dumps({"creatorAlias": alias, "publicationId": public, "event": event}, sort_keys=True, separators=(",", ":"))
        key = _key(raw)
        self.assertNotEqual(key, sha256(raw.encode("ascii")).hexdigest())
        self.assertEqual(key, sha256(("pointify-regular-downstream-v1\n" + raw).encode("ascii")).hexdigest())
        class BindingDB(FakeDB):
            def __init__(self, outcome=None):
                super().__init__()
                self.outcome = outcome
                self.paths = []
            def read(self, tx, path, *, require_complete):
                if require_complete is not True:
                    raise AssertionError("incomplete read")
                self.paths.append(path)
                if path[0] == "regularGalleryStableSlots":
                    return (NS(fields={"designId": ident, "authGeneration": 1, "stableId": stable}),)
                if path == (COLLECTION, key):
                    return (self.outcome,)
                raise AssertionError("unexpected path")
        with patch.object(inventory, "resolve_creator_enrollment", return_value=scope), \
             patch.object(inventory, "_opaque", return_value=public):
            db = BindingDB()
            phases = []
            self.assertEqual(inventory._historical_diagnostic_binding(db, phases.append), stable)
            self.assertEqual(phases, ["owner-binding"])
            self.assertEqual(db.transactions, [True])
            self.assertEqual(len(db.paths), 1)
        with patch("regular_downstream_outcome._current", return_value=object()) as current:
            phases = []
            db = BindingDB()
            self.assertTrue(inventory._historical_diagnostic_claim_read(db, stable, raw, phases.append))
            self.assertEqual(phases, ["claim-current", "downstream-outcome"])
            self.assertEqual(db.paths, [(COLLECTION, key)])
            self.assertEqual(db.transactions, [True])
            current.assert_called_once_with(db, "synthetic-read-tx", raw, expected_stable=stable)
            existing = BindingDB(outcome=object())
            with self.assertRaises(inventory.Unavailable):
                inventory._historical_diagnostic_claim_read(existing, stable, raw, phases.append)
            self.assertEqual(existing.paths, [(COLLECTION, key)])
            self.assertEqual(existing.transactions, [True])
            stale = BindingDB()
            current.side_effect = ValueError("synthetic stale source")
            with self.assertRaises(ValueError):
                inventory._historical_diagnostic_claim_read(stale, stable, raw, phases.append)
            self.assertEqual(stale.paths, [])
            self.assertEqual(stale.transactions, [True])

    def test_historical_probe_never_calls_claim_postclaim_or_dispatch_even_on_success(self):
        from regular_event_v2_adapter import PublicLocator
        alias, public, source = (inventory.HISTORICAL_DIAGNOSTIC_ALIAS,
                                 inventory.HISTORICAL_DIAGNOSTIC_PUBLIC_ID,
                                 inventory.HISTORICAL_DIAGNOSTIC_SOURCE)
        event = {"schema": 2, "kind": "regular", "visibility": "current", "revision": 1,
                 "wake": PublicLocator(alias, public).wake(), "fence": "a"*64, "commitment": "b"*64}
        raw = json.dumps({"creatorAlias": alias, "publicationId": public, "event": event}, sort_keys=True, separators=(",", ":"))
        candidate = NS(dispatch_inputs=lambda: {"event": raw})
        db = FakeDB()
        called = []
        def emit(message, *, flush):
            called.append(message)
        def denied_closure():
            raise AssertionError("postclaim closure invoked")
        def prove_ok(raw_arg, source_arg, native, github, *, note):
            self.assertEqual((raw_arg, source_arg), (raw, source))
            note("all-preclaim-passed")
            return denied_closure
        def prove_no(raw_arg, source_arg, native, github, *, note):
            note("old-jobs")
            raise ValueError("synthetic private exception must not be logged")
        with patch.object(inventory, "_historical_diagnostic_binding", return_value="d"*64), \
             patch.object(inventory, "_historical_diagnostic_claim_read", return_value=True) as read_claim, \
             patch("regular_downstream_outcome.HISTORICAL_WIRE_SHA256", sha256(raw.encode("ascii")).hexdigest()), \
             patch("regular_event_v2_adapter.prepare_from_committed", return_value=candidate), \
             patch.object(inventory, "gallery_deadline_scope", side_effect=lambda _: nullcontext()), \
             patch("gallery_event_review_receiver.prove_historical_prewrite_absence", side_effect=prove_ok) as proof, \
             patch("regular_downstream_outcome.claim_verified_historical_owner_redrive") as claim, \
             patch("regular_event_runtime.make_gallery_event_sender") as sender:
            self.assertIsNone(inventory._run_historical_readonly_diagnostic(lambda: db, "a"*40, github=object(), emit=emit))
            proof.assert_not_called()
            with patch("regular_downstream_outcome.HISTORICAL_WIRE_SHA256", "0"*64):
                self.assertFalse(inventory._run_historical_readonly_diagnostic(lambda: db, source, github=object(), emit=emit))
            proof.assert_not_called()
            read_claim.assert_not_called()
            self.assertTrue(called[-1].endswith("phase=wire-pin result=proof-rejected"))
            called.clear()
            self.assertTrue(inventory._run_historical_readonly_diagnostic(lambda: db, source, github=object(), emit=emit))
            self.assertEqual(len(called), 2)
            self.assertIn("wireSha256=" + sha256(raw.encode("ascii")).hexdigest(), called[0])
            self.assertTrue(called[1].endswith("phase=all-preclaim-passed"))
            read_claim.assert_called_once()
            claim.assert_not_called()
            sender.assert_not_called()
            proof.side_effect = prove_no
            self.assertFalse(inventory._run_historical_readonly_diagnostic(lambda: db, source, github=object(), emit=emit))
            self.assertTrue(called[-1].endswith("phase=old-jobs result=proof-rejected"))
            read_claim.assert_called_once()
            self.assertNotIn("synthetic private", str(called))
            claim.assert_not_called()
            sender.assert_not_called()
            self.assertEqual(db.transactions, [])

    def _target(self, kind="legacy-regular", stored=None):
        stored = stored if stored is not None else asset()
        return {"type":kind, "publicId":PUBLIC, "stem":stored["descriptor"]["stem"],
                "pngSha256":stored["pngSha256"], "profileSha256":stored["profileSha256"]}

    def test_recovery_native_exact_pair_never_changes_metadata_route(self):
        stored = asset()
        target = self._target("native-regular", stored)
        with fixture() as (db, row), patch.object(inventory, "read_current_regular_catalog_assets", return_value=stored) as read:
            with self.assertRaises(inventory.Unavailable):
                inventory.read_creator_recovery_asset(db, ALIAS, expected_revision=REV, target=target)
            read.assert_not_called()
            result = inventory.read_creator_recovery_asset(db, ALIAS, expected_revision=REV, target=target, enabled=True)
            read.assert_called_once_with(db, "synthetic-read-tx", row.internal_id,
                            source_version=row.version, published_at=row.published)
            self.assertEqual(db.transactions, [True])
            self.assertEqual(result["kind"], "creator-regular-exact-recovery-asset")
            proof, = result["rows"]
            self.assertEqual(b64decode(proof["pngBase64"]), stored["png"])
            self.assertEqual(b64decode(proof["profileBase64"]), stored["profile"])
            self.assertEqual(proof["pngSize"], len(stored["png"]))
            self.assertEqual(proof["profileSize"], len(stored["profile"]))
            self.assertEqual(proof["creatorName"], SCOPE.public_name)
            wire = json.dumps([ALIAS, REV, target, SCOPE.public_name], sort_keys=True,
                              separators=(",", ":"), ensure_ascii=True).encode("ascii")
            self.assertEqual(proof["creatorCommitment"], sha256(wire).hexdigest())
            self.assertNotIn("synthetic-private-source", str(result))
            self.assertNotIn("not exported", str(result))
            metadata = selected(db, "native-regular")
            self.assertNotIn("Base64", str(metadata))
            self.assertNotIn("creatorName", metadata["rows"][0])
            self.assertNotIn("creatorCommitment", metadata["rows"][0])
            invalid = NS(**(vars(SCOPE) | {"public_name":"local arbitrary name"}))
            with patch.object(inventory, "_enumerate", return_value=(invalid, {PUBLIC:row}, REV, 1)), \
                    self.assertRaises(inventory.Unavailable):
                inventory.read_creator_recovery_asset(db, ALIAS, expected_revision=REV, target=target, enabled=True)
            for change in ({"stem":"cursor-"+"f"*64}, {"pngSha256":"f"*64},
                           {"profileSha256":"f"*64}, {"publicId":"f"*32}, {"sourceId":"private"}):
                with self.subTest(change=change), self.assertRaises(inventory.Unavailable):
                    inventory.read_creator_recovery_asset(db, ALIAS, expected_revision=REV,
                            target=target | change, enabled=True)
            with self.assertRaises(inventory.Unavailable):
                inventory.read_creator_recovery_asset(db, ALIAS, expected_revision="f"*64,
                            target=target, enabled=True)

    def test_recovery_legacy_requires_exact_existing_witness_and_post_guest(self):
        stored = asset()
        witness = NS(profile=stored["profile"], profile_sha256=stored["profileSha256"])
        source = NS(version=DATE, published_at=DATE)
        target = self._target(stored=stored)
        with fixture("legacy-regular") as (db, row), ExitStack() as st:
            pre = st.enter_context(patch.object(inventory, "read_public_legacy_vector", return_value={"synthetic":"guest"}))
            st.enter_context(patch.object(inventory, "_capture_tx_source", return_value=source))
            st.enter_context(patch.object(inventory, "read_legacy_public_regular_witness", return_value=witness))
            read = st.enter_context(patch.object(inventory, "read_legacy_assets", return_value=stored))
            post = st.enter_context(patch.object(inventory, "verify_legacy_public_guest", return_value=witness))
            result = inventory.read_creator_recovery_asset(db, ALIAS, expected_revision=REV, target=target, enabled=True)
            self.assertEqual(db.transactions, [True, True])
            pre.assert_called_once_with(row.internal_id)
            read.assert_called_once_with(db, "synthetic-read-tx", witness)
            post.assert_called_once_with(source)
            self.assertEqual(b64decode(result["rows"][0]["pngBase64"]), stored["png"])
            self.assertEqual(b64decode(result["rows"][0]["profileBase64"]), witness.profile)
            post.return_value = object()
            with self.assertRaises(inventory.Unavailable):
                inventory.read_creator_recovery_asset(db, ALIAS, expected_revision=REV, target=target, enabled=True)
            post.return_value = witness
            changed = NS(**(vars(SCOPE) | {"public_name":"@lunar_otter_1235"}))
            with patch.object(inventory, "_enumerate", side_effect=[(SCOPE, {PUBLIC:row}, REV, 1),
                                                                      (changed, {PUBLIC:row}, REV, 1)]), \
                    self.assertRaises(inventory.Unavailable):
                inventory.read_creator_recovery_asset(db, ALIAS, expected_revision=REV, target=target, enabled=True)
            read.return_value = stored | {"profile":b"changed"}
            with self.assertRaises(inventory.Unavailable):
                inventory.read_creator_recovery_asset(db, ALIAS, expected_revision=REV, target=target, enabled=True)
            read.return_value = stored
            with patch.object(inventory, "MAX_REGULAR_PROFILE_BYTES", 1), self.assertRaises(inventory.Unavailable):
                inventory.read_creator_recovery_asset(db, ALIAS, expected_revision=REV, target=target, enabled=True)

    def test_recovery_handler_exact_writer_gate_default_off_and_single_target(self):
        from regular_gallery_github_library import WRITER_AUDIENCE, WRITER_CLAIMS
        def response(app, data, path=inventory.RECOVERY_ROUTE):
            body = json.dumps(data).encode("ascii")
            status = []
            env = {"PATH_INFO":path,"REQUEST_METHOD":"POST","CONTENT_TYPE":"application/json",
                   "CONTENT_LENGTH":str(len(body)), "wsgi.input":BytesIO(body), "HTTP_AUTHORIZATION":"Bearer synthetic"}
            payload = b"".join(app(env, lambda code, headers: status.append(code)))
            return status[0], json.loads(payload)
        valid = {"schema":1,"creatorAlias":ALIAS,"expectedRevision":REV,"target":self._target("native-regular")}
        def no_db():
            raise AssertionError("DB before exact admission")
        with patch("regular_gallery_github_read._verify", return_value=False) as verify:
            app = inventory._make_recovery_asset(no_db, object(), reviewed_alias=ALIAS)
            self.assertTrue(response(app, valid)[0].startswith("404"))
            verify.assert_not_called()
            app = inventory._make_recovery_asset(no_db, object(), enabled=True, reviewed_alias=ALIAS)
            self.assertTrue(response(app, valid)[0].startswith("403"))
            self.assertEqual(verify.call_args.kwargs["audience"], WRITER_AUDIENCE)
            self.assertEqual(verify.call_args.kwargs["required"], WRITER_CLAIMS)
        with patch("regular_gallery_github_read._verify", return_value=True):
            app = inventory._make_recovery_asset(no_db, object(), enabled=True, reviewed_alias=ALIAS)
            for bad in (valid | {"creatorAlias":"f"*32}, valid | {"expectedRevision":None},
                        valid | {"target":[valid["target"]]}, valid | {"targets":[valid["target"]]},
                        valid | {"target":valid["target"] | {"type":"expert"}},
                        valid | {"target":valid["target"] | {"sourceId":"private"}}):
                with self.subTest(bad=bad):
                    self.assertTrue(response(app, bad)[0].startswith("400"))
            with fixture() as (db, _), patch.object(inventory, "read_current_regular_catalog_assets", return_value=asset()):
                app = inventory._make_recovery_asset(lambda:db, object(), enabled=True, reviewed_alias=ALIAS)
                status, result = response(app, valid)
                self.assertTrue(status.startswith("200"))
                self.assertEqual(result["kind"], "creator-regular-exact-recovery-asset")
                self.assertEqual(len(result["rows"]), 1)


class DiamondReadOnlyDiagnosticTest(TestCase):
    def test_exact_protected_one_native_batch_between_inert_discovery_requests(self):
        from gallery_event_review_receiver import DIAMOND_DIAGNOSTIC_SOURCE as source
        alias = inventory.HISTORICAL_DIAGNOSTIC_ALIAS
        body = {"schema": 1, "creatorAlias": alias, "expectedRevision": None, "targets": []}
        target = {"type":"native-regular", "publicId":PUBLIC}
        batch = body | {"expectedRevision": REV, "targets": [target]}
        report = {"schema": 1, "creatorAlias": alias, "rows": []}
        verified = target | {"creatorAlias":alias, "revision":REV, "status":"verified",
                             "pngSha256":"a"*64, "profileSha256":"b"*64}
        proved = report | {"kind":"creator-regular-exact-proof-scope", "revision":REV, "rows":[verified]}
        db = FakeDB()
        def run(data=body, approved=source, reviewed=alias, auth=True, enabled=True,
                result=report, target_result=None):
            raw = json.dumps(data).encode("ascii")
            env = {"PATH_INFO": inventory.ROUTE, "REQUEST_METHOD": "POST", "CONTENT_TYPE": "application/json",
                   "CONTENT_LENGTH": str(len(raw)), "wsgi.input": BytesIO(raw), "HTTP_AUTHORIZATION": "Bearer synthetic"}
            statuses, order = [], []
            def scoped_read(*args, **kwargs):
                if kwargs.get("_diagnostic_public") is not None:
                    order.append("target")
                    self.assertEqual(kwargs["_diagnostic_public"], PUBLIC)
                    self.assertEqual(kwargs["targets"], tuple(data["targets"]))
                    self.assertEqual(kwargs["expected_revision"], REV)
                    if isinstance(target_result, Exception):
                        raise target_result
                    return proved if target_result is None else target_result
                order.append("full")
                if isinstance(result, Exception):
                    raise result
                return result
            def diagnose(*args):
                order.append("probe")
                self.assertEqual(args[1:], (source, PUBLIC))
                return False
            with patch("regular_gallery_github_read._verify", return_value=auth), \
                 patch.object(inventory, "read_creator_inventory_scope", side_effect=scoped_read), \
                 patch.object(inventory, "_diamond_diagnostic_binding", return_value=("d"*64, PUBLIC)), \
                 patch.object(inventory, "_run_diamond_readonly_diagnostic", side_effect=diagnose):
                app = inventory._make_inventory(lambda: db, object(), enabled=enabled, reviewed_alias=reviewed,
                                                diamond_source=approved)
                response = json.loads(b"".join(app(env, lambda status, _: statuses.append(status))))
                return statuses[0], response, order
        self.assertEqual(run(), ("200 OK", report, ["full"]))
        self.assertEqual(run(data=batch, result=proved), ("200 OK", proved, ["target", "probe", "full"]))
        self.assertEqual(run(), ("200 OK", report, ["full"]))
        self.assertEqual(run(data=batch, result=proved, approved=None)[2], ["full"])
        self.assertEqual(run(data=batch, result=proved, approved="a"*40)[2], ["full"])
        self.assertEqual(run(auth=False)[2], [])
        self.assertEqual(run(enabled=False)[2], [])
        self.assertEqual(run(reviewed=ALIAS, data=body | {"creatorAlias": ALIAS})[2], ["full"])
        for malformed in (report, proved | {"rows":[verified | {"status":"unresolved"}]},
                          proved | {"rows":proved["rows"]*2}, proved | {"revision":"f"*64},
                          proved | {"rows":[verified | {"creatorAlias":ALIAS}]},
                          proved | {"rows":[verified | {"pngSha256":"wrong"}]}):
            self.assertEqual(run(data=batch, target_result=malformed)[2], ["target", "full"])
        other = {"type":"native-regular", "publicId":"f"*32}
        full = proved | {"rows":proved["rows"]+[verified | other]}
        two = batch | {"targets":[target, other]}
        self.assertEqual(run(data=two, result=full), ("200 OK", full, ["target", "probe", "full"]))
        # A failure of an unrelated asset in the normal full batch cannot hide
        # the earlier independently verified target diagnostic. Response stays 503.
        self.assertEqual(run(data=two, result=TimeoutError("synthetic unrelated")),
                         ("503 Service Unavailable", {"status":"unavailable"}, ["target", "probe", "full"]))
        # A ghost/foreign member is rejected by the entire key membership proof.
        self.assertEqual(run(data=two, target_result=inventory.Unavailable())[2], ["target", "full"])
        self.assertEqual(run(data=batch | {"targets":[target, target]})[2], [])
        self.assertEqual(run(data=batch | {"targets":[other]})[2], ["full"])
        self.assertEqual(run(data=batch | {"targets":[target | {"type":"legacy-regular"}]})[2], ["full"])
        self.assertEqual(db.transactions, [])

    def test_target_only_proof_validates_all_current_keys_before_read(self):
        other = "f"*32
        keys = ({"type":"native-regular", "publicId":PUBLIC}, {"type":"native-regular", "publicId":other})
        other_row = inventory._Candidate("native-regular", other, "synthetic-unrelated", DATE, DATE)
        with fixture() as (db, row), patch.object(inventory, "_enumerate", return_value=(SCOPE, {PUBLIC:row, other:other_row}, REV, 0)), \
             patch.object(inventory, "read_current_regular_catalog_assets", return_value=asset()) as read:
            result = inventory.read_creator_inventory_scope(db, ALIAS, expected_revision=REV,
                            targets=keys, _diagnostic_public=PUBLIC)
            self.assertEqual([x["publicId"] for x in result["rows"]], [PUBLIC])
            read.assert_called_once_with(db, "synthetic-read-tx", row.internal_id, source_version=row.version, published_at=row.published)
            self.assertEqual(db.transactions, [True])
        with fixture() as (db, _), patch.object(inventory, "read_current_regular_catalog_assets") as read:
            for bad_rev, bad_keys in ((REV, keys), ("f"*64, keys[:1]),
                                      (REV, keys[:1]*2), (REV, (keys[0] | {"type":"legacy-regular"},))):
                with self.assertRaises(inventory.Unavailable):
                    inventory.read_creator_inventory_scope(db, ALIAS, expected_revision=bad_rev,
                                targets=bad_keys, _diagnostic_public=PUBLIC)
            read.assert_not_called()
            self.assertTrue(all(db.transactions))

    def test_enumerate_batches_existing_head_stable_reads_without_reordering(self):
        db = FakeDB()
        rows = [("synthetic-a", DATE, DATE), ("synthetic-b", DATE, DATE)]
        proof = NS(version=DATE)
        calls = []
        def read(tx, *paths, mask, require_complete):
            calls.append(paths)
            self.assertEqual(mask, ["schema"])
            self.assertIs(require_complete, True)
            return proof, proof, None, None
        db.read = read
        with patch.object(inventory, "resolve_creator_enrollment", return_value=SCOPE), \
             patch.object(inventory, "_regular_rows", return_value=iter(rows)):
            _, candidates, revision, unresolved = inventory._enumerate(db, "tx", ALIAS, lambda:None)
        self.assertEqual(len(calls), 1)
        self.assertEqual(len(calls[0]), 4)
        self.assertEqual([calls[0][i] for i in (0,2)], [("regularGalleryHeads", row[0]) for row in rows])
        self.assertEqual([row.kind for row in candidates.values()], ["native-regular", "legacy-regular"])
        self.assertEqual(unresolved, 0)
        self.assertTrue(inventory._valid(revision, inventory.HEX))

    def test_full_ten_slot_inventory_preserves_membership_across_two_bounded_reads(self):
        db = FakeDB()
        rows = [("synthetic-slot-" + str(slot), DATE, DATE) for slot in range(1, 11)]
        proof = NS(version=DATE)
        paths, values, expected = [], {}, []
        for index, (ident, version, published) in enumerate(rows):
            stable = sha256(("pointify-regular-private-slot-v1\n" + ident).encode("ascii")).hexdigest()
            head_path, stable_path = ("regularGalleryHeads", ident), ("regularGalleryStableSlots", stable)
            paths.extend((head_path, stable_path))
            legacy = index == 8
            values[head_path] = values[stable_path] = None if legacy else proof
            expected.append([inventory._opaque(SCOPE, "regular", ident),
                             "legacy-regular" if legacy else "native-regular", version, published,
                             "" if legacy else DATE, "" if legacy else DATE])
        calls = []
        short_second = False
        def read(tx, *requested, mask, require_complete):
            self.assertEqual(tx, "tx")
            self.assertEqual(mask, ["schema"])
            self.assertIs(require_complete, True)
            calls.append(requested)
            self.assertLessEqual(len(requested), 16)
            result = [values[path] for path in requested]
            return result[:-1] if short_second and len(calls) == 2 else result
        db.read = read
        with patch.object(inventory, "resolve_creator_enrollment", return_value=SCOPE), \
             patch.object(inventory, "_regular_rows", side_effect=lambda *args: iter(rows)):
            _, candidates, revision, unresolved = inventory._enumerate(db, "tx", ALIAS, lambda:None)
            self.assertEqual(calls, [tuple(paths[:16]), tuple(paths[16:])])
            self.assertEqual(list(candidates), [row[0] for row in expected])
            self.assertEqual([candidate.kind for candidate in candidates.values()], [row[1] for row in expected])
            self.assertEqual(revision, inventory._revision(SCOPE, expected))
            self.assertEqual(unresolved, 0)
            calls.clear()
            short_second = True
            with self.assertRaises(inventory.Unavailable):
                inventory._enumerate(db, "tx", ALIAS, lambda:None)
            self.assertEqual(calls, [tuple(paths[:16]), tuple(paths[16:])])
        self.assertEqual(db.transactions, [])

    def test_same_begun_predicate_read_only_and_no_reopen_of_other_phases(self):
        import regular_downstream_outcome as downstream
        stable, raw, key = "d"*64, "synthetic wire", downstream.DIAMOND_WIRE_KEY
        original = {"schema": 1, "wireHash": key, "firstRunId": downstream.DIAMOND_RUN_ID,
                    "firstSource": downstream.DIAMOND_SOURCE, "runId": downstream.DIAMOND_RUN_ID,
                    "source": downstream.DIAMOND_SOURCE, "attempt": 1, "phase": "begun"}
        class DB(FakeDB):
            state = original
            def read(self, tx, path, *, require_complete):
                if not require_complete or path != (downstream.COLLECTION, key):
                    raise AssertionError("unexpected proof read")
                return (None if self.state is None else NS(fields=self.state, version="synthetic"),)
        db = DB()
        with patch.object(downstream, "_key", return_value=key), patch.object(downstream, "_current", return_value=object()) as current:
            self.assertTrue(downstream.verify_diamond_owner_preclaim(db, stable, raw))
            current.assert_called_once_with(db, "synthetic-read-tx", raw, expected_stable=stable)
            for rejected in (None, original | {"phase":"mutation_started"}, original | {"phase":"prewrite_failed"},
                             original | {"phase":"redrive_claimed", "diamondNextSource":"b"*40},
                             original | {"runId":"123"}):
                db.state = rejected
                with self.assertRaises(ValueError):
                    downstream.verify_diamond_owner_preclaim(db, stable, raw)
            db.state = original
            current.side_effect = ValueError("stale current proof")
            with self.assertRaises(ValueError):
                downstream.verify_diamond_owner_preclaim(db, stable, raw)
        self.assertTrue(all(db.transactions))

    def test_diagnostic_only_calls_read_only_then_selective_get_proof(self):
        from gallery_event_review_receiver import DIAMOND_DIAGNOSTIC_SOURCE as source
        raw, stable = json.dumps({"creatorAlias":inventory.HISTORICAL_DIAGNOSTIC_ALIAS, "publicationId":PUBLIC}), "d"*64
        candidate = NS(dispatch_inputs=lambda: {"event": raw})
        emitted = []
        def emit(message, *, flush):
            emitted.append(message)
        def denied_closure():
            raise AssertionError("postclaim callback forbidden")
        def prove(raw_arg, source_arg, native, github, *, note, diagnostic):
            self.assertEqual((raw_arg, source_arg, diagnostic), (raw, source, True))
            note("old-run-path")
            return denied_closure
        with patch.object(inventory, "_diamond_diagnostic_binding", return_value=(stable, PUBLIC)), \
             patch("regular_event_v2_adapter.prepare_from_committed", return_value=candidate), \
             patch("regular_downstream_outcome.diamond_exact_wire", return_value=True) as wire, \
             patch("regular_downstream_outcome.verify_diamond_owner_preclaim", return_value=True) as claim_read, \
             patch("gallery_event_review_receiver.prove_diamond_begin_failure_absence", side_effect=prove) as proof, \
             patch("regular_downstream_outcome.claim_verified_diamond_owner_redrive") as claim, \
             patch("regular_event_runtime.make_gallery_event_sender") as sender, \
             patch.object(inventory, "gallery_deadline_scope", side_effect=lambda _: nullcontext()):
            db = FakeDB()
            self.assertIsNone(inventory._run_diamond_readonly_diagnostic(lambda: db, "a"*40, PUBLIC, github=object(), emit=emit))
            wire.return_value = False
            self.assertFalse(inventory._run_diamond_readonly_diagnostic(lambda: db, source, PUBLIC, github=object(), emit=emit))
            self.assertTrue(emitted[-1].endswith("phase=wire-pin result=proof-rejected"))
            proof.assert_not_called()
            wire.return_value = True
            self.assertTrue(inventory._run_diamond_readonly_diagnostic(lambda: db, source, PUBLIC, github=object(), emit=emit))
            self.assertEqual(claim_read.call_count, 2)
            self.assertTrue(emitted[-1].endswith("phase=all-preclaim-passed"))
            claim_read.return_value = False
            self.assertFalse(inventory._run_diamond_readonly_diagnostic(lambda: db, source, PUBLIC, github=object(), emit=emit))
            self.assertTrue(emitted[-1].endswith("phase=claim-current result=proof-rejected"))
            proof.assert_called_once()
            claim.assert_not_called()
            sender.assert_not_called()
            self.assertEqual(db.transactions, [])


if __name__ == "__main__":
    main()
