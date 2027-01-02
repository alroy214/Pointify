"""Decisive real-sibling regression tests for rev2 integrated Firestore-only backend.

Executes ALL 4 REAL sibling files from Drive package 1HAZImjoe1yMT247twFJ3kMIc-UB8N9ra
(NO stubs replacing those 4 files!):
  - backend/scripts/firebase_gallery_vector.py
  - backend/prototypes/regular-gallery-final-artifact/regular_firestore_contract.py
  - backend/prototypes/regular-gallery-final-artifact/regular_content_replacement.py
  - backend/prototypes/regular-gallery-final-artifact/regular_event_v2_adapter.py

PLUS all real integrated backend candidate files:
  - direct_index.py, regular_firebase_direct.py, regular_web_projection.py
  - regular_publication_mount.py, preview_mount.py, render_wsgi.py
  - expert_credit_projection.py
  - creator_portfolio_enrollment.py, firestore_server.py (from backend-3062dc)

Only the 4 unshipped transitive helper modules imported by those real sibling files
(regular_commit_prepare, regular_final_contract, creator_portfolio_guest,
gallery_event_v2_contract) use minimal test-only shims in sys.modules.
"""
from dataclasses import dataclass
from hashlib import sha256
from io import BytesIO
import json
import os
from pathlib import Path
import re
import sys
import types
import unittest
from unittest.mock import Mock, patch

from PIL import Image

TESTS_DIR = Path(__file__).resolve().parent
CANDIDATE_ROOT = TESTS_DIR.parents[1]
BACKEND_ROOT = CANDIDATE_ROOT / "backend"
EXPERT_PUB_ROOT = BACKEND_ROOT / "prototypes" / "expert-community-publisher"

_priority_paths = [
    str(TESTS_DIR),
    str(EXPERT_PUB_ROOT / "hosting" / "render"),
    str(EXPERT_PUB_ROOT / "hosting"),
    str(EXPERT_PUB_ROOT / "recipe-v2"),
    str(EXPERT_PUB_ROOT),
    str(BACKEND_ROOT / "prototypes" / "regular-gallery-final-artifact"),
    str(BACKEND_ROOT / "scripts"),
]
for p in reversed(_priority_paths):
    if p in sys.path:
        sys.path.remove(p)
    sys.path.insert(0, p)


# ZERO test shims! Preload ALL 4 real previously-missing closure helpers + ALL 4 real sibling files directly.
import regular_commit_prepare as real_rcp
import regular_final_contract as real_rfc_final
import creator_portfolio_guest as real_cpg
import gallery_event_v2_contract as real_gev2c

import firebase_gallery_vector as real_fgv
import regular_firestore_contract as real_rfc
import regular_content_replacement as real_rcr
import regular_event_v2_adapter as real_rev2

from firebase_gallery_projection import token as expert_asset_token
from direct_index import CAPACITY as INDEX_CAPACITY, INDEX, ROOT, prepare_index, read_page_ids
from expert_credit_projection import (
    ASSET_BINDINGS as EXP_ASSET_BINDINGS,
    ASSETS as EXP_ASSETS,
    CREDIT_BINDINGS as EXP_CREDIT_BINDINGS,
    CREDITS as EXP_CREDITS,
    FEATURE as EXP_CREDIT_FEATURE,
    MEDIA as EXP_MEDIA,
    OWNER_CREDITS as EXP_OWNER_CREDITS,
    READ_READY as EXP_CREDIT_READY,
    expert_credit_asset_id,
    project_expert_credit,
    retire_expert_credit,
    retire_owner_all_public_projections as real_retire_owner_all_public_projections,
)
from firestore_server import Document, Firestore, Timestamp, decode_fields, fields as encode_fields, native_erasure_operation_path
import publication_gateway as real_pub_gw
from regular_firebase_direct import (
    ADMISSIONS, MAX_REVISION, SIGNAL, direct_public_id,
    prepare_direct_admission, publish_regular_direct, retire_regular_direct,
)
from regular_web_projection import ASSETS, BINDINGS, BINDING_KEYS, FEATURE, PUBLIC_KEYS, READ_READY
from render_wsgi import _PREVIEW_RENDER, create_app
from test_rules_budget_and_gates import Rev2RulesEvalHarness
import vector_account_visibility as real_vav

PROJECT = "pointify-community-preview"
PREFIX = f"projects/{PROJECT}/databases/(default)/documents"
UID_ALPHA = "synth_alpha_001"
UID_BETA = "synth_beta_002"
NONCE_ALPHA = "d" * 64
NONCE_BETA = "e" * 64
AT = "2026-12-20T00:00:01Z"
CREATED = "2026-12-20T00:00:00Z"
INCARNATION = "1797724800:0"
AUTH_TIME = 1760000000

ENV_DIRECT = dict(
    _PREVIEW_RENDER,
    POINTIFY_V2_PUBLICATION_API="1",
    GOOGLE_CLOUD_PROJECT=PROJECT,
    POINTIFY_REGULAR_FINALIZE_ENABLED="1",
    POINTIFY_PREVIEW_REGULAR_REPLACEMENT="1",
    POINTIFY_RENDER_DIRECT_REGULAR_GALLERY="1",
)

EXPECTED_CLOSURE_SHAS = {
    "regular_commit_prepare": (
        "backend/prototypes/regular-gallery-final-artifact/regular_commit_prepare.py",
        "567c115803b3f7ec6609e029a77c2e52ac4cf005665b90853a5a23d18ebc0bb6",
    ),
    "regular_final_contract": (
        "backend/prototypes/regular-gallery-final-artifact/regular_final_contract.py",
        "aa99d864dffad643014c7a3deb3a7bd65c0c407cdd0c013f9a6ccdf65be360d4",
    ),
    "creator_portfolio_guest": (
        "backend/scripts/creator_portfolio_guest.py",
        "bc1d3db6f4756235bf9de61cc2d5d2e4ada946aec4cbd33a71ce4cf58f13bd4a",
    ),
    "gallery_event_v2_contract": (
        "backend/prototypes/regular-gallery-final-artifact/gallery_event_v2_contract.py",
        "3711aa042ffc7f9d64555c3db37da33399f1e36ab9627e8dfd0efd95879b8e6e",
    ),
}


def retire_owner_all_public_projections(db,uid,*,enabled=False,allow_create_anchor=True):
    # Fixture caller pin comes from its original consent, never rereads the
    # mutable operation during retries.
    return real_retire_owner_all_public_projections(db,uid,enabled=enabled,
        expected_client_receipt=sha256(("fixture-receipt:"+uid).encode()).hexdigest(),
        expected_requested_at=Timestamp(AT),expected_generation=1740000000000,allow_create_anchor=allow_create_anchor)


def _render_png(color="white"):
    img = Image.new("RGBA", (100, 100))
    img.paste(color, (12, 8, 64, 64))
    buf = BytesIO()
    img.save(buf, format="PNG")
    return buf.getvalue()


class RealContractFirestore:
    prefix = PREFIX
    path = Firestore.path
    write = Firestore.write

    def __init__(self):
        stamp = Timestamp(AT)
        self.rows = {
            ("config", "community"): Document(AT, {
                "enabled": True, "publicReadEnabled": True, "writesEnabled": True,
                FEATURE: True, READ_READY: True,
            }),
        }
        for uid, handle, nonce, fill in (
            (UID_ALPHA, "lunar_otter_1234", NONCE_ALPHA, -1),
            (UID_BETA, "amber_fox_2048", NONCE_BETA, -14379167),
        ):
            head = {"schema": 1, "operationId": nonce, "committedAt": stamp}
            self.rows[("designs", f"{uid}_1")] = Document(AT, {
                "ownerUid": uid, "slot": "1", "version": 1, "hasImage": False, "status": "published",
                "publishedAt": stamp, "updatedAt": stamp, "createdAt": Timestamp(CREATED),
                "pointer": {
                    "shape": "Arrow", "fill": fill, "outline": -16777216,
                    "size": 24, "stroke": 1, "opacity": 0.9, "x": 0.25, "y": 0.3,
                },
            })
            self.rows[("regularGalleryHeads", f"{uid}_1")] = Document(AT, head)
            self.rows[("regularGalleryOperations", nonce)] = Document(AT, head | {"designId": f"{uid}_1", "action": "publish"})
            self.rows[("communityAccountErasureAccountGenerations", uid)] = Document(AT, {"createdAtMs": 1740000000000})
            self.rows[("profiles", uid)] = Document(AT, {"handle": handle, "displayName": handle})
        self.commits = []
        self.reject_writes = False

    def read(self, tx, *paths, require_complete=True, mask=None):
        assert tx == "fixture"
        rows = [self.rows.get(k) for k in paths]
        if mask is None:
            return rows
        return [
            None if r is None else Document(r.version, {k: v for k, v in r.fields.items() if k in mask})
            for r in rows
        ]

    def request(self, method, endpoint, body=None):
        assert method == "POST" and endpoint == ":runQuery"
        sq = body["structuredQuery"]
        col = sq["from"][0]["collectionId"]
        flt = sq["where"]["fieldFilter"]
        field_name = flt["field"]["fieldPath"]
        target_val = decode_fields({"v": flt["value"]})["v"]
        limit = sq.get("limit", 100)
        out = []
        for (c, doc_id), doc in sorted(self.rows.items()):
            if c == col and doc.fields.get(field_name) == target_val:
                selected = [x["fieldPath"] for x in sq.get("select", {}).get("fields", [])]
                data = {k: v for k, v in doc.fields.items() if not selected or k in selected}
                out.append({"document": {"name": self.path((c, doc_id)), "fields": encode_fields(data)}, "readTime": doc.version})
                if len(out) >= limit:
                    break
        return out or [{"readTime": AT}]

    def _apply_writes(self, writes):
        if self.reject_writes:
            raise RuntimeError("synthetic transaction rejected")
        commit = f"2026-12-20T00:00:08.{len(self.commits):03}Z"
        changes = {}
        seen_keys = set()
        for w in writes:
            raw = w.get("update")
            name = w["delete"] if raw is None else raw["name"]
            key = tuple(name.split("/documents/", 1)[1].split("/", 1))
            assert key not in seen_keys, f"duplicate write in single transaction for {key}"
            seen_keys.add(key)
            old = self.rows.get(key)
            if "currentDocument" in w:
                expected = w["currentDocument"]
                assert expected == ({"exists": False} if old is None else {"updateTime": old.version}), (
                    f"precondition mismatch for {key}: {expected} vs {old}"
                )
            if raw is None:
                assert old is not None
                changes[key] = None
                continue
            data = decode_fields(raw.get("fields", {}))
            if w.get("updateMask"):
                merged = dict(old.fields) if old is not None else {}
                for fp in w["updateMask"].get("fieldPaths", []):
                    if fp in data:
                        merged[fp] = data[fp]
                    else:
                        merged.pop(fp, None)
                data = merged
            for tf in w.get("updateTransforms", []):
                assert tf["setToServerValue"] == "REQUEST_TIME"
                data[tf["fieldPath"]] = Timestamp(commit)
            changes[key] = Document(commit, data)
        for key, value in changes.items():
            if value is None:
                del self.rows[key]
            else:
                self.rows[key] = value
        self.commits.append(changes)
        return changes

    def transact(self, callback, *, read_only=False):
        value, writes = callback("fixture")
        if writes:
            assert not read_only
            self._apply_writes(writes)
        return value

    def set_config(self, **updates):
        old = self.rows[("config", "community")]
        self.rows[("config", "community")] = Document(
            f"2026-12-20T00:00:15.{len(self.commits):03}Z", old.fields | updates,
        )

    def as_rules_docs(self):
        return {k: dict(v.fields) for k, v in self.rows.items()}


class PreviewFirestoreAdapter:
    """Faithful PreviewFirestore wrapper over RealContractFirestore for real publication_gateway._publish/_withdraw."""

    def __init__(self, client: RealContractFirestore):
        self.client = client

    def path(self, rel):
        return f"{PREFIX}/{rel}"

    def request(self, op, body):
        if op == "beginTransaction":
            return {"transaction": "fixture"}
        if op == "rollback":
            return {}
        if op == "batchGet":
            out = []
            mask = body.get("mask", {}).get("fieldPaths")
            for name in body["documents"]:
                key = tuple(name.split("/documents/", 1)[1].split("/", 1))
                row = self.client.rows.get(key)
                if row is None:
                    out.append({"missing": name, "readTime": AT})
                else:
                    f = {k: v for k, v in row.fields.items() if mask is None or k in mask}
                    out.append({"found": {"name": name, "fields": encode_fields(f), "updateTime": row.version}, "readTime": row.version})
            return out
        if op == "commit":
            self.client._apply_writes(body["writes"])
            return {}
        raise AssertionError(f"Unsupported op {op}")


def wsgi_call(app, path, method="POST", body=None, origin=None, auth=None):
    data = b"" if body is None else json.dumps(body).encode("utf-8")
    env = {"PATH_INFO": path, "REQUEST_METHOD": method, "wsgi.input": BytesIO(data)}
    if body is not None:
        env.update(CONTENT_LENGTH=str(len(data)), CONTENT_TYPE="application/json")
    if origin is not None:
        env["HTTP_ORIGIN"] = origin
    if auth is not None:
        env["HTTP_AUTHORIZATION"] = auth
    meta = []
    payload = b"".join(app(env, lambda status, headers: meta.append((status, dict(headers)))))
    return meta[0][0], meta[0][1], payload


class Rev2RealSiblingRegressionTests(unittest.TestCase):
    def test_00_real_sibling_and_closure_modules_loaded_with_exact_sha(self):
        # 1. All 4 real sibling files loaded directly from backend/ (zero stubs)
        for mod, expected_suffix in (
            (real_fgv, "backend/scripts/firebase_gallery_vector.py"),
            (real_rfc, "backend/prototypes/regular-gallery-final-artifact/regular_firestore_contract.py"),
            (real_rcr, "backend/prototypes/regular-gallery-final-artifact/regular_content_replacement.py"),
            (real_rev2, "backend/prototypes/regular-gallery-final-artifact/regular_event_v2_adapter.py"),
        ):
            resolved = Path(mod.__file__).resolve()
            self.assertTrue(
                str(resolved).endswith(expected_suffix),
                f"Expected real sibling {expected_suffix}, got {resolved}",
            )

        # 2. All 4 previously missing closure helpers preloaded directly with exact __file__ AND SHA-256 (ZERO shims!)
        for mod, name in (
            (real_rcp, "regular_commit_prepare"),
            (real_rfc_final, "regular_final_contract"),
            (real_cpg, "creator_portfolio_guest"),
            (real_gev2c, "gallery_event_v2_contract"),
        ):
            expected_suffix, expected_sha = EXPECTED_CLOSURE_SHAS[name]
            resolved = Path(mod.__file__).resolve()
            self.assertTrue(
                str(resolved).endswith(expected_suffix),
                f"Expected real closure helper {expected_suffix}, got {resolved}",
            )
            actual_sha = sha256(resolved.read_bytes()).hexdigest()
            self.assertEqual(actual_sha, expected_sha, f"SHA mismatch for {name}")

        # 3. stage-preview.sh copies expert_credit_projection.py
        stage_script = (EXPERT_PUB_ROOT / "hosting" / "stage-preview.sh").read_text(encoding="utf-8")
        self.assertIn("expert_credit_projection", stage_script)

    def _mount_app(self, db):
        tokens = {
            "token-alpha": {"sub": UID_ALPHA, "auth_time": AUTH_TIME, "email_verified": True},
            "token-beta": {"sub": UID_BETA, "auth_time": AUTH_TIME, "email_verified": True},
            "token-unverified": {"sub": UID_ALPHA, "auth_time": AUTH_TIME, "email_verified": False},
        }
        fake_gh_sender = Mock(side_effect=AssertionError("GitHub sender MUST NEVER be invoked during Firestore cutover"))
        fake_expert = Mock(return_value=lambda env, start: (start("200 OK", [("Content-Length", "2")]), [b"{}"])[1])
        renders = [0]

        def counting_render(rec, *, trusted_revision):
            renders[0] += 1
            return _render_png("white" if rec["pointer"]["fill"] == -1 else "red")

        def verify(bearer):
            if bearer not in tokens:
                raise ValueError("invalid bearer")
            return tokens[bearer]

        patches = [
            patch("render_wsgi.staged_worker", return_value=lambda env, start: []),
            patch("preview_mount.adc_supplier", return_value=lambda: "synthetic"),
            patch("preview_mount.preview_claims", side_effect=verify),
            patch("regular_publication_mount.staged_renderer", return_value=counting_render),
            patch("firestore_server.Firestore", return_value=db),
            patch("publication_gateway.make_publication_wsgi", fake_expert),
            patch.dict(
                sys.modules,
                {"gallery_event_app_sender": types.SimpleNamespace(configured_gallery_event_sender=lambda *a, **kw: fake_gh_sender)},
            ),
        ]
        for p in patches:
            p.start()
            self.addCleanup(p.stop)
        return fake_gh_sender, fake_expert, renders

    def test_01_real_sibling_finalize_replay_and_erasure_owner_fence_retirement(self):
        """Exact independent reproduction & fix: finalize(200, 2 commits, 1 render), replay(200, unchanged),
        a preparation fence retains identity; actual owner erasure consent retires and bumps signal."""
        db = RealContractFirestore()
        gh_sender, _, renders = self._mount_app(db)

        with patch.dict(os.environ, ENV_DIRECT, clear=True):
            app = create_app()
            fin = {"candidateNonce": NONCE_ALPHA, "deliveryReceipt": 1}

            # 1. Finalize -> 200 ready/accepted, 2 commits, 1 render
            st, _, body = wsgi_call(app, "/api/expert/v2/regular/slots/1/finalize", "POST", fin, auth="Bearer token-alpha")
            self.assertEqual((st, json.loads(body)), ("200 OK", {"status": "ready", "delivery": "accepted"}))
            self.assertEqual(len(db.commits), 2)
            self.assertEqual(renders[0], 1)

            (stable,) = tuple(k[1] for k in db.rows if k[0] == "regularGalleryStableReverse")
            pub_id = direct_public_id(stable, "regular")
            self.assertEqual(db.rows[SIGNAL].fields, {"schema": 1, "revision": 1})
            self.assertEqual(set(db.rows[(ASSETS, pub_id)].fields), PUBLIC_KEYS)
            self.assertEqual(set(db.rows[(BINDINGS, pub_id)].fields), BINDING_KEYS)

            # 2. Same nonce replay -> 200 ready/accepted, 0 new commits, still 1 render
            st2, _, body2 = wsgi_call(app, "/api/expert/v2/regular/slots/1/finalize", "POST", fin, auth="Bearer token-alpha")
            self.assertEqual((st2, json.loads(body2)), ("200 OK", {"status": "ready", "delivery": "accepted"}))
            self.assertEqual(len(db.commits), 2)
            self.assertEqual(renders[0], 1)

            # 3. Add exact native erasure owner fence (independent reviewer reproduction trigger!)
            _, erase = native_erasure_operation_path(UID_ALPHA)
            db.rows[("communityAccountErasureOwnerFences", erase)] = Document(
                "2026-12-20T00:00:09Z",
                {"schema": 1, "operation": erase, "uid": UID_ALPHA, "createdAtMs": 1740000000000, "state": "ready"},
            )

            # Wrong owner / wrong incarnation / anonymous MUST STILL fail closed (zero auth weakening!)
            self.assertEqual(
                wsgi_call(app, "/api/expert/v2/regular/slots/1/reconcile", "POST", {"incarnation": INCARNATION, "deliveryReceipt": 1}, auth="Bearer token-beta")[0],
                "409 Conflict",
            )
            self.assertEqual(
                wsgi_call(app, "/api/expert/v2/regular/slots/1/reconcile", "POST", {"incarnation": "1797724899:0", "deliveryReceipt": 1}, auth="Bearer token-alpha")[0],
                "409 Conflict",
            )
            self.assertEqual(
                wsgi_call(app, "/api/expert/v2/regular/slots/1/reconcile", "POST", {"incarnation": INCARNATION, "deliveryReceipt": 1})[0],
                "401 Unauthorized",
            )
            self.assertEqual(
                wsgi_call(app, "/api/expert/v2/regular/slots/1/reconcile", "POST", {"incarnation": INCARNATION, "deliveryReceipt": 1}, auth="Bearer token-unverified")[0],
                "403 Forbidden",
            )

            # A readiness fence alone is not consent; preserve the publication identity.
            st_fence, _, _ = wsgi_call(app, "/api/expert/v2/regular/slots/1/reconcile", "POST",
                                      {"incarnation": INCARNATION, "deliveryReceipt": 1}, auth="Bearer token-alpha")
            self.assertEqual(st_fence, "503 Service Unavailable")
            self.assertEqual(db.rows[(ADMISSIONS, pub_id)].fields["visibility"], "current")
            self.assertEqual(db.rows[SIGNAL].fields["revision"], 1)
            col, key = native_erasure_operation_path(UID_ALPHA)
            self._seed_erasure_consent(db,UID_ALPHA,stamp="2026-12-20T00:00:10Z")
            # 4. Actual owner consent is terminal, atomically tombstoning ASSETS/BINDINGS,
            # removing from index, retiring ADMISSIONS, and bumping SIGNAL to revision 2!
            st3, _, body3 = wsgi_call(
                app, "/api/expert/v2/regular/slots/1/reconcile", "POST",
                {"incarnation": INCARNATION, "deliveryReceipt": 1}, auth="Bearer token-alpha",
            )
            self.assertEqual((st3, json.loads(body3)), ("200 OK", {"status": "reconciled", "delivery": "accepted"}))
            self.assertEqual(db.rows[SIGNAL].fields, {"schema": 1, "revision": 2})
            tombstone = {"schema": 1, "id": pub_id, "state": "retired"}
            self.assertEqual(db.rows[(ASSETS, pub_id)].fields, tombstone)
            self.assertEqual(db.rows[(BINDINGS, pub_id)].fields, tombstone)
            self.assertEqual(db.rows[(ADMISSIONS, pub_id)].fields["visibility"], "retired")
            self.assertEqual(db.transact(lambda tx: (read_page_ids(db, tx), []), read_only=True), ([], False))

            # Rules immediately deny direct known-ID GET as well
            self.assertFalse(Rev2RulesEvalHarness(db.as_rules_docs()).eval_request("communityGalleryRegularWebAssets", pub_id, "get"))
            gh_sender.assert_not_called()

    def test_02_global_flag_off_and_visibility_hide_trusted_retirement(self):
        """Trusted retire_regular_direct preserves reversible gates and retires only actual erasure consent."""
        for trigger in ("global_public_read_off", "account_visibility_hidden", "erasure_operation_created"):
            with self.subTest(trigger=trigger):
                db = RealContractFirestore()
                self._mount_app(db)
                with patch.dict(os.environ, ENV_DIRECT, clear=True):
                    app = create_app()
                    st, _, _ = wsgi_call(
                        app, "/api/expert/v2/regular/slots/1/finalize", "POST",
                        {"candidateNonce": NONCE_ALPHA, "deliveryReceipt": 1}, auth="Bearer token-alpha",
                    )
                    self.assertEqual(st, "200 OK")
                (stable,) = tuple(k[1] for k in db.rows if k[0] == "regularGalleryStableReverse")
                pub_id = direct_public_id(stable, "regular")

                if trigger == "global_public_read_off":
                    db.set_config(publicReadEnabled=False)
                elif trigger == "account_visibility_hidden":
                    db.rows[("communityVectorOwnerVisibility", UID_ALPHA)] = Document("2026-12-20T00:00:12Z", {"state": "hidden"})
                elif trigger == "erasure_operation_created":
                    col, key = native_erasure_operation_path(UID_ALPHA)
                    self._seed_erasure_consent(db,UID_ALPHA,stamp="2026-12-20T00:00:12Z",state="requested")

                if trigger != "erasure_operation_created":
                    before = dict(db.rows)
                    self.assertEqual(retire_regular_direct(db, stable, enabled=True), "pending")
                    self.assertEqual(db.rows, before)
                    self.assertEqual(db.rows[(ADMISSIONS, pub_id)].fields["visibility"], "current")
                    continue
                self.assertEqual(retire_regular_direct(db, stable, enabled=True), "accepted")
                tombstone = {"schema": 1, "id": pub_id, "state": "retired"}
                self.assertEqual(db.rows[(ASSETS, pub_id)].fields, tombstone)
                self.assertEqual(db.rows[(BINDINGS, pub_id)].fields, tombstone)
                self.assertEqual(db.rows[SIGNAL].fields["revision"], 2)
                self.assertEqual(db.transact(lambda tx: (read_page_ids(db, tx), []), read_only=True), ([], False))
                self.assertFalse(Rev2RulesEvalHarness(db.as_rules_docs()).eval_request("communityGalleryRegularWebAssets", pub_id, "get"))

    def test_03_native_replacement_receipt_contract_with_real_replacement_module(self):
        """Pending replacement returns exact single-field 503 retry_same_request; retry returns 200 updated+accepted; unchanged returns 200 unchanged."""
        db = RealContractFirestore()
        gh_sender, _, renders = self._mount_app(db)

        with patch.dict(os.environ, ENV_DIRECT, clear=True):
            app = create_app()
            st, _, _ = wsgi_call(
                app, "/api/expert/v2/regular/slots/1/finalize", "POST",
                {"candidateNonce": NONCE_ALPHA, "deliveryReceipt": 1}, auth="Bearer token-alpha",
            )
            self.assertEqual(st, "200 OK")
            self.assertEqual(renders[0], 1)

            # Turn READ_READY off BEFORE replace -> canonical replace commits, direct delivery is pending ->
            # MUST return exact single-field 503 {"status":"retry_same_request"} (NOT false 200!)
            db.set_config(**{READ_READY: False})
            new_ptr = {
                "shape": "Ring", "fill": -65536, "outline": -16777216,
                "size": 28, "stroke": 2, "opacity": 0.9, "x": 0.4, "y": 0.4,
            }
            req = {"incarnation": INCARNATION, "expectedRevision": AT, "requestId": "c" * 64, "pointer": new_ptr}
            st_pend, _, body_pend = wsgi_call(app, "/api/expert/v2/regular/slots/1/replace", "POST", req, auth="Bearer token-alpha")
            self.assertEqual((st_pend, json.loads(body_pend)), ("503 Service Unavailable", {"status": "retry_same_request"}))
            self.assertEqual(renders[0], 2)
            self.assertEqual(db.rows[SIGNAL].fields["revision"], 1)

            # Re-enable READ_READY and replay EXACT same replace request -> 200 updated+accepted, 0 extra renders!
            db.set_config(**{READ_READY: True})
            st_ok, _, body_ok = wsgi_call(app, "/api/expert/v2/regular/slots/1/replace", "POST", req, auth="Bearer token-alpha")
            self.assertEqual((st_ok, json.loads(body_ok)), ("200 OK", {"status": "updated", "delivery": "accepted"}))
            self.assertEqual(renders[0], 2)
            self.assertEqual(db.rows[SIGNAL].fields["revision"], 2)

            # Unchanged replacement returns exact single-field 200 {"status":"unchanged"}
            st_rev, _, rev_body = wsgi_call(app, "/api/expert/v2/regular/slots/1/replacement-status", "POST", {"incarnation": INCARNATION}, auth="Bearer token-alpha")
            self.assertEqual(st_rev, "200 OK")
            cur_rev = json.loads(rev_body)["revision"]
            st_unch, _, body_unch = wsgi_call(
                app, "/api/expert/v2/regular/slots/1/replace", "POST",
                {"incarnation": INCARNATION, "expectedRevision": cur_rev, "requestId": "f" * 64, "pointer": new_ptr},
                auth="Bearer token-alpha",
            )
            self.assertEqual((st_unch, json.loads(body_unch)), ("200 OK", {"status": "unchanged"}))
            gh_sender.assert_not_called()

    def test_04_cutover_unmounts_all_legacy_routes_strips_expert_github_and_fails_closed_when_incomplete(self):
        """Finding D: /gallery/library-*, /api/expert/v2/creator/*, gallery downloads, and GitHub senders (Regular & Expert)
        are all disabled on cutover; incomplete or conflicting activation fails closed."""
        db = RealContractFirestore()
        gh_sender, expert_factory, _ = self._mount_app(db)

        # 1. Clean Firestore-only cutover: ALL legacy Render data routes return 404 + zero CORS; Expert mount gets NO GitHub sender
        with patch.dict(os.environ, ENV_DIRECT, clear=True):
            app = create_app(catalog_snapshot_configured=True, creator_guest_configured=True)
            for path in (
                "/api/expert/v2/gallery-direct-v1/catalog",
                "/api/expert/v2/gallery/library-manifest",
                "/api/expert/v2/gallery/library-catalog",
                "/api/expert/v2/gallery/library-asset",
                "/api/expert/v2/gallery/library-bundle",
                "/api/expert/v2/gallery/top-three-snapshot",
                "/api/expert/v2/gallery/downloads",
                "/api/expert/v2/creator/" + "a" * 32,
                "/api/expert/v2/regular/gallery-proof",
                "/api/expert/v2/regular/gallery-assets",
            ):
                st, headers, payload = wsgi_call(app, path, "GET", origin="https://pointify.web.app")
                self.assertEqual((st, json.loads(payload)), ("404 Not Found", {"status": "not_found"}), path)
                self.assertNotIn("Access-Control-Allow-Origin", headers)

            # Trigger gateway() via finalize and verify publication_gateway got NO post_commit_dispatch (Expert GitHub sender stripped!)
            st, _, _ = wsgi_call(
                app, "/api/expert/v2/regular/slots/1/finalize", "POST",
                {"candidateNonce": NONCE_ALPHA, "deliveryReceipt": 1}, auth="Bearer token-alpha",
            )
            self.assertEqual(st, "200 OK")
            self.assertTrue(expert_factory.called)
            _, expert_kwargs = expert_factory.call_args
            self.assertNotIn("post_commit_dispatch", expert_kwargs)
            self.assertIs(expert_kwargs.get("direct_expert_image_projection"), True)
            gh_sender.assert_not_called()

        # 2. Incomplete activation (missing POINTIFY_REGULAR_FINALIZE_ENABLED) -> fails closed (404, zero fallback!)
        incomplete_env = dict(ENV_DIRECT)
        del incomplete_env["POINTIFY_REGULAR_FINALIZE_ENABLED"]
        with patch.dict(os.environ, incomplete_env, clear=True):
            app = create_app(creator_guest_configured=True)
            self.assertEqual(
                wsgi_call(app, "/api/expert/v2/regular/slots/1/finalize", "POST", {"candidateNonce": NONCE_ALPHA}, auth="Bearer token-alpha")[0],
                "404 Not Found",
            )
            self.assertEqual(wsgi_call(app, "/api/expert/v2/creator/" + "a" * 32, "GET")[0], "404 Not Found")

        # 3. Conflicting legacy Render flag simultaneously set -> fails closed (404 on BOTH legacy and client routes!)
        for conflict_flag in (
            "POINTIFY_GALLERY_DOWNLOADS_ENABLED",
            "POINTIFY_RENDER_GALLERY_LIBRARY_OIDC_V1",
            "POINTIFY_RENDER_CREATOR_PORTFOLIO_GUEST_V1",
            "POINTIFY_RENDER_REGULAR_GALLERY_DISPATCH_V1",
        ):
            with self.subTest(conflict_flag=conflict_flag):
                conflict_env = dict(ENV_DIRECT, **{conflict_flag: "1"})
                with patch.dict(os.environ, conflict_env, clear=True):
                    app = create_app()
                    self.assertEqual(
                        wsgi_call(app, "/api/expert/v2/regular/slots/1/finalize", "POST", {"candidateNonce": NONCE_ALPHA}, auth="Bearer token-alpha")[0],
                        "404 Not Found",
                    )
                    self.assertEqual(wsgi_call(app, "/api/expert/v2/gallery/library-catalog", "GET")[0], "404 Not Found")

    def test_05_verified_expert_credit_projection_conflict_denial_and_atomic_retirement(self):
        """Finding B: verified Expert credit projection is default-off, rejects conflicts/spoofed titles, and atomically retires."""
        db = RealContractFirestore()
        # Enroll Alpha first via finalize so creator_portfolio_enrollment exists
        self._mount_app(db)
        with patch.dict(os.environ, ENV_DIRECT, clear=True):
            app = create_app()
            self.assertEqual(
                wsgi_call(app, "/api/expert/v2/regular/slots/1/finalize", "POST", {"candidateNonce": NONCE_ALPHA, "deliveryReceipt": 1}, auth="Bearer token-alpha")[0],
                "200 OK",
            )

        pub_id = sha256(b"expert-pub-1").hexdigest()
        asset_id = expert_asset_token("expert",pub_id,AT)
        png = _render_png("white")
        png_sha = sha256(png).hexdigest()
        owner_key = sha256(UID_ALPHA.encode()).hexdigest()
        stamp = Timestamp(AT)

        db.rows[(EXP_ASSETS, asset_id)] = Document(AT, {
            "schema": 1, "publicationId": pub_id, "mime": "image/png", "sha256": png_sha,
            "hotspotX": 0.25, "hotspotY": 0.25, "payload": png,
        })
        db.rows[(EXP_ASSET_BINDINGS, asset_id)] = Document(AT, {
            "schema": 1, "ownerUid": UID_ALPHA, "generation": 1740000000000,
            "sourceId": pub_id, "publishedAt": stamp,
            "visibility": {"vector": False, "owner": False, "expert": False},
            "guestAssetReadEnabled": True,
        })
        db.rows[(EXP_MEDIA, pub_id)] = Document(AT, {
            "status": "published", "ownerKey": owner_key, "publicationVisibility": "visible",
            "publishedAt": stamp, "mime": "image/png", "sha256": png_sha,
            "hotspotX": 0.25, "hotspotY": 0.25, "payload": png,
        })

        # Default-off: without config flags, project_expert_credit writes NOTHING
        self.assertEqual(project_expert_credit(db, asset_id, enabled=True), "pending")
        self.assertNotIn((EXP_CREDITS, asset_id), db.rows)

        # Enable flags -> atomic projection of verified credit + binding + signal bump!
        db.set_config(**{EXP_CREDIT_FEATURE: True, EXP_CREDIT_READY: True})
        reviewed_title = Document(AT, {"schema": 1, "publicationId": pub_id, "sha256": png_sha, "title": "Solar Comet"})
        self.assertEqual(project_expert_credit(db, asset_id, enabled=True, reviewed_title_doc=reviewed_title), "accepted")
        self.assertEqual(db.rows[(EXP_CREDITS, asset_id)].fields, {
            "schema": 1, "publicationId": pub_id, "sha256": png_sha, "title": "Solar Comet", "creator": "@lunar_otter_1234",
        })
        self.assertEqual(db.rows[(EXP_CREDIT_BINDINGS, asset_id)].fields["uid"], UID_ALPHA)
        self.assertEqual(db.rows[SIGNAL].fields["revision"], 2)

        # Mismatched title digest rejected fail-closed!
        bad_title = Document(AT, {"schema": 1, "publicationId": pub_id, "sha256": "0" * 64, "title": "Fake Title"})
        self.assertEqual(project_expert_credit(db, asset_id, enabled=True, reviewed_title_doc=bad_title), "pending")

        # Hide is reversible; only actual withdraw retires.
        db.rows[(EXP_MEDIA, pub_id)] = Document("2026-12-20T00:00:20Z", db.rows[(EXP_MEDIA, pub_id)].fields | {"publicationVisibility": "hidden"})
        before = dict(db.rows)
        self.assertEqual(retire_expert_credit(db, asset_id, enabled=True), "pending")
        self.assertEqual(db.rows, before)
        db.rows[(EXP_MEDIA, pub_id)] = Document("2026-12-20T00:00:21Z", {"status": "withdrawn", "ownerKey": owner_key})
        self.assertEqual(retire_expert_credit(db, asset_id, enabled=True), "accepted")
        tomb = {"schema": 1, "id": asset_id, "state": "retired"}
        self.assertEqual(db.rows[(EXP_CREDITS, asset_id)].fields, tomb)
        self.assertEqual(db.rows[(EXP_CREDIT_BINDINGS, asset_id)].fields, tomb)
        self.assertEqual(db.rows[SIGNAL].fields["revision"], 3)

    def _seed_expert_ready_job(self, db, uid, job_id, png):
        owner_key = sha256(uid.encode()).hexdigest()
        ident = f"{owner_key}-{job_id}"
        png_sha = sha256(png).hexdigest()
        db.rows[("config", "expertRecipeQueue")] = Document(AT, {
            "enabled": True, "verifiedUsersEnabled": True, "requireAttributedPublicMedia": True,
        })
        db.rows[("expertV2TrustedJobs", ident)] = Document(AT, {
            "owner": owner_key, "status": "ready", "reviewSha256": png_sha,
        })
        db.rows[("expertV2PrivateReviews", ident)] = Document(AT, {
            "ownerUid": uid, "createdAt": Timestamp("2026-12-20T00:05:00Z"),
            "payload": png, "sha256": png_sha, "mime": "image/png",
            "hotspotX": 0.25, "hotspotY": 0.25,
        })
        pub_id = sha256(ident.encode()).hexdigest()
        return owner_key, ident, pub_id, png_sha

    def _seed_erasure_consent(self, db, uid, *, stamp=AT, state="preparing"):
        collection,key=native_erasure_operation_path(uid)
        receipt=sha256(("fixture-receipt:"+uid).encode()).hexdigest()
        db.rows[(collection,key)]=Document(stamp,{"schema":1,"uid":uid,"createdAtMs":1740000000000,
            "state":state,"clientReceipt":receipt,"requestedAt":Timestamp(stamp)})
        db.rows[("communityAccountErasureClientReceipts",receipt)]=Document(stamp,{"state":"in_process"})
        return collection,key,receipt

    def _seed_canonical_expert_credit(self, db, uid, job, color="green"):
        """Native commit fixture, then exact canonical projection proof (producer separately tested)."""
        from datetime import datetime, timezone
        pw=PreviewFirestoreAdapter(db)
        owner,_,pub,digest=self._seed_expert_ready_job(db,uid,job,_render_png(color))
        db.set_config(**{EXP_CREDIT_FEATURE:False,EXP_CREDIT_READY:False})
        real_pub_gw._publish(pw,uid,job,digest,lambda:datetime(2026,12,20,0,10,tzinfo=timezone.utc),
                             creator_enrollment=True,direct_credit_projection=True)
        media=db.rows[(EXP_MEDIA,pub)]
        stamp=media.fields["publishedAt"]
        aid=expert_asset_token("expert",pub,stamp.value)
        db.rows[(EXP_ASSETS,aid)]=Document(media.version,{"schema":1,"publicationId":pub,
            **{key:media.fields[key] for key in ("mime","sha256","hotspotX","hotspotY","payload")}})
        db.rows[(EXP_ASSET_BINDINGS,aid)]=Document(media.version,{"schema":1,"ownerUid":uid,
            "generation":1740000000000,"sourceId":pub,"publishedAt":stamp,
            "visibility":{"vector":False,"owner":False,"expert":False},"guestAssetReadEnabled":True})
        db.set_config(**{EXP_CREDIT_FEATURE:True,EXP_CREDIT_READY:True})
        self.assertEqual(project_expert_credit(db,aid,enabled=True),"accepted")
        return owner,pub,aid

    def test_06_trusted_expert_publish_withdraw_and_visibility_hide_same_transaction_wiring(self):
        """Rev3 HOLD-2: Expert credit projection/retirement wired into real publication_gateway._publish/_withdraw,
        vector_account_visibility.change_visibility/suppress_held_design, and erasure retirement in the SAME transaction."""
        from datetime import datetime, timezone
        clock = lambda: datetime(2026, 12, 20, 0, 10, 0, tzinfo=timezone.utc)

        db = RealContractFirestore()
        self._mount_app(db)
        with patch.dict(os.environ, ENV_DIRECT, clear=True):
            app = create_app()
            self.assertEqual(
                wsgi_call(app, "/api/expert/v2/regular/slots/1/finalize", "POST", {"candidateNonce": NONCE_ALPHA, "deliveryReceipt": 1}, auth="Bearer token-alpha")[0],
                "200 OK",
            )
        self.assertEqual(db.rows[SIGNAL].fields["revision"], 1)
        (stable_alpha,) = tuple(k[1] for k in db.rows if k[0] == "regularGalleryStableReverse")
        reg_pub_id = direct_public_id(stable_alpha, "regular")

        pw = PreviewFirestoreAdapter(db)
        png1 = _render_png("blue")
        job1 = "a" * 64
        owner_key, _, pub1, sha1 = self._seed_expert_ready_job(db, UID_ALPHA, job1, png1)

        # 1. Default OFF: real _publish with direct_credit_projection=True creates 0 credits when config flags are OFF
        commits_before = len(db.commits)
        got1 = real_pub_gw._publish(pw, UID_ALPHA, job1, sha1, clock, creator_enrollment=True, direct_credit_projection=True)
        self.assertEqual(got1, pub1)
        self.assertEqual(len(db.commits), commits_before + 1)
        aid1 = expert_credit_asset_id(pub1, db.rows[(EXP_MEDIA,pub1)].fields["publishedAt"])
        self.assertNotIn((EXP_CREDITS, aid1), db.rows)
        self.assertNotIn((EXP_CREDIT_BINDINGS, aid1), db.rows)
        self.assertEqual(db.rows[SIGNAL].fields["revision"], 1)

        # 2. Real native commitment + independently exact timestamp-derived public projection.
        owner_key,pub2,aid2=self._seed_canonical_expert_credit(db,UID_ALPHA,"b"*64)
        self.assertEqual(db.rows[(EXP_CREDITS,aid2)].fields["creator"],"@lunar_otter_1234")
        self.assertEqual(db.rows[(EXP_OWNER_CREDITS,owner_key)].fields["ids"],[aid2])
        self.assertEqual(db.rows[SIGNAL].fields["revision"],2)
        db.set_config(**{EXP_CREDIT_FEATURE:False,EXP_CREDIT_READY:False})
        commits_before=len(db.commits)
        real_pub_gw._withdraw(pw,UID_ALPHA,"b"*64,direct_credit_projection=True)
        self.assertEqual(len(db.commits),commits_before+1)
        self.assertEqual(db.rows[(EXP_CREDITS,aid2)].fields,{"schema":1,"id":aid2,"state":"retired"})
        self.assertEqual(db.rows[(EXP_OWNER_CREDITS,owner_key)].fields["ids"],[])
        self.assertEqual(db.rows[SIGNAL].fields["revision"],3)
        owner_key,pub3,aid3=self._seed_canonical_expert_credit(db,UID_ALPHA,"c"*64,color="yellow")
        self.assertEqual(db.rows[SIGNAL].fields["revision"],4)

        from copy import deepcopy
        before = deepcopy({k: db.rows[k] for k in ((ADMISSIONS, reg_pub_id), (ASSETS, reg_pub_id),
            (BINDINGS, reg_pub_id), ROOT, (EXP_CREDITS, aid3), (EXP_CREDIT_BINDINGS, aid3),
            (EXP_OWNER_CREDITS, owner_key))})
        commits_before = len(db.commits)
        vis_reply = real_vav.change_visibility(
            db, verified_uid=UID_ALPHA, email_verified=True, hidden=True, expected_revision=0,
        )
        self.assertEqual(vis_reply, {"state": "hidden", "revision": 1})
        self.assertEqual(len(db.commits), commits_before + 1)
        self.assertEqual({k:db.rows[k] for k in before}, before)
        self.assertEqual(db.rows[SIGNAL].fields["revision"],5)
        restore = real_vav.change_visibility(db, verified_uid=UID_ALPHA,email_verified=True,
                                             hidden=False,expected_revision=1)
        self.assertEqual(restore, {"state":"visible","revision":2})
        self.assertEqual({k:db.rows[k] for k in before}, before)
        self.assertEqual(db.rows[SIGNAL].fields["revision"],6)
        real_vav.change_visibility(db,verified_uid=UID_ALPHA,email_verified=True,hidden=True,expected_revision=2)
        self.assertTrue(real_vav.suppress_held_design(db,verified_uid=UID_ALPHA,email_verified=True,slot=1))
        self.assertEqual(db.rows[(ADMISSIONS,reg_pub_id)].fields["visibility"],"retired")
        self.assertEqual(db.rows[(EXP_CREDITS,aid3)].fields,before[(EXP_CREDITS,aid3)].fields)
        self.assertEqual(db.rows[SIGNAL].fields["revision"],8)
        self.assertEqual(real_vav.change_visibility(db,verified_uid=UID_ALPHA,email_verified=True,hidden=False,expected_revision=3),
                         {"state":"visible","revision":4})
        self.assertEqual(db.rows[("designs",UID_ALPHA+"_1")].fields["status"],"hidden")
        self.assertEqual(db.rows[(ADMISSIONS,reg_pub_id)].fields["visibility"],"retired")
        self.assertEqual(db.rows[(EXP_CREDITS,aid3)].fields,before[(EXP_CREDITS,aid3)].fields)
        self.assertEqual(db.rows[SIGNAL].fields["revision"],9)
        self.assertEqual(retire_owner_all_public_projections(db, UID_BETA, enabled=True), "pending")
        col, erase_beta = native_erasure_operation_path(UID_BETA)
        self._seed_erasure_consent(db,UID_BETA)
        self.assertEqual(retire_owner_all_public_projections(db, UID_BETA, enabled=True), "accepted")

    def test_06b_corrupt_expert_owner_index_cannot_retire_beta(self):
        db=RealContractFirestore()
        self._mount_app(db)
        beta_key,pub,aid=self._seed_canonical_expert_credit(db,UID_BETA,"b"*64)
        alpha_key=sha256(UID_ALPHA.encode()).hexdigest()
        db.rows[(EXP_OWNER_CREDITS,alpha_key)]=Document(AT,{"schema":1,"ids":[aid]})
        col,key=native_erasure_operation_path(UID_ALPHA)
        self._seed_erasure_consent(db,UID_ALPHA)
        before=dict(db.rows)
        self.assertEqual(retire_owner_all_public_projections(db,UID_ALPHA,enabled=True),"pending")
        self.assertEqual(db.rows,before)
        self.assertEqual(db.rows[(EXP_CREDITS,aid)].fields["creator"],"@amber_fox_2048")

    def test_06c_corrupt_regular_slot_reverse_cannot_retire_beta(self):
        from regular_firebase_direct import _opaque
        db=RealContractFirestore()
        self._mount_app(db)
        with patch.dict(os.environ,ENV_DIRECT,clear=True):
            app=create_app()
            status,_,_=wsgi_call(app,"/api/expert/v2/regular/slots/1/finalize","POST",
                                  {"candidateNonce":NONCE_BETA,"deliveryReceipt":1},auth="Bearer token-beta")
            self.assertEqual(status,"200 OK")
        beta_stable=next(k[1] for k in db.rows if k[0]=="regularGalleryStableReverse")
        beta_id=direct_public_id(beta_stable,"regular")
        beta_key=_opaque("pointify-regular-private-slot-v1",UID_BETA+"_1")
        alpha_key=_opaque("pointify-regular-private-slot-v1",UID_ALPHA+"_1")
        beta_row=db.rows[("regularGalleryStableSlots",beta_key)]
        db.rows[("regularGalleryStableSlots",alpha_key)]=Document(beta_row.version,beta_row.fields|{"designId":UID_ALPHA+"_1"})
        col,key=native_erasure_operation_path(UID_ALPHA)
        self._seed_erasure_consent(db,UID_ALPHA)
        before=dict(db.rows)
        self.assertEqual(retire_owner_all_public_projections(db,UID_ALPHA,enabled=True),"pending")
        self.assertEqual(db.rows,before)
        self.assertEqual(db.rows[(ADMISSIONS,beta_id)].fields["visibility"],"current")

    def test_06d_actual_same_owner_erasure_preserves_other_owner(self):
        from copy import deepcopy
        db=RealContractFirestore()
        self._mount_app(db)
        with patch.dict(os.environ,ENV_DIRECT,clear=True):
            app=create_app()
            for nonce,auth in ((NONCE_ALPHA,"token-alpha"),(NONCE_BETA,"token-beta")):
                status,_,_=wsgi_call(app,"/api/expert/v2/regular/slots/1/finalize","POST",
                                      {"candidateNonce":nonce,"deliveryReceipt":1},auth="Bearer "+auth)
                self.assertEqual(status,"200 OK")
        regular_ids={row.fields["uid"]:key[1] for key,row in db.rows.items() if key[0]==BINDINGS}
        a_owner,_,a_credit=self._seed_canonical_expert_credit(db,UID_ALPHA,"b"*64)
        b_owner,_,b_credit=self._seed_canonical_expert_credit(db,UID_BETA,"c"*64)
        a,b=regular_ids[UID_ALPHA],regular_ids[UID_BETA]
        foreign_keys=[(ADMISSIONS,b),(ASSETS,b),(BINDINGS,b),(EXP_CREDITS,b_credit),
                      (EXP_CREDIT_BINDINGS,b_credit),(EXP_ASSETS,b_credit),(EXP_ASSET_BINDINGS,b_credit),
                      (EXP_OWNER_CREDITS,b_owner)]
        foreign=deepcopy({k:db.rows[k] for k in foreign_keys})
        col,key,receipt=self._seed_erasure_consent(db,UID_ALPHA)
        del db.rows[("communityAccountErasureClientReceipts",receipt)]
        before=deepcopy(db.rows)
        self.assertEqual(retire_owner_all_public_projections(db,UID_ALPHA,enabled=True),"pending")
        self.assertEqual(db.rows,before)
        self._seed_erasure_consent(db,UID_ALPHA)
        revision=db.rows[SIGNAL].fields["revision"]
        commits=len(db.commits)
        self.assertEqual(retire_owner_all_public_projections(db,UID_ALPHA,enabled=True),"accepted")
        self.assertEqual(len(db.commits),commits+1)
        self.assertEqual(db.rows[SIGNAL].fields["revision"],revision+1)
        self.assertEqual(db.rows[(ADMISSIONS,a)].fields["visibility"],"retired")
        self.assertEqual(db.rows[(ASSETS,a)].fields,{"schema":1,"id":a,"state":"retired"})
        self.assertEqual(db.rows[(EXP_CREDITS,a_credit)].fields,{"schema":1,"id":a_credit,"state":"retired"})
        self.assertEqual(db.rows[(EXP_OWNER_CREDITS,a_owner)].fields["ids"],[])
        self.assertEqual({k:db.rows[k] for k in foreign_keys},foreign)
        self.assertEqual(db.transact(lambda tx:(read_page_ids(db,tx),[]),read_only=True),([b],False))

    def _native_producer_publish(self, db, uid, job, *, admit=True):
        import expert_image_postcommit as producer
        import firebase_expert_image_pages as pages
        from datetime import datetime, timezone
        if pages.CURRENT not in db.rows:
            rev, manifest = pages.plan_pages([])
            db.rows[pages.CURRENT] = Document(AT, {"enabled": True, "expertImagePageRevision": rev, "unrelated": "retain"})
            for key, page in manifest.items():
                db.rows[(pages.PAGES,key)] = Document(AT,page)
                db.rows[(pages.RECEIPTS,key)] = Document(AT,{"revision":rev,"page":page})
        db.set_config(**{EXP_CREDIT_FEATURE:True, EXP_CREDIT_READY:True})
        owner,_,pub,digest=self._seed_expert_ready_job(db,uid,job,_render_png("cyan"))
        # Native review must predate actual persisted REQUEST_TIME of fixture transport.
        ident=owner+"-"+job
        db.rows[("expertV2PrivateReviews",ident)] = Document(AT,db.rows[("expertV2PrivateReviews",ident)].fields|{"createdAt":Timestamp(AT)})
        pw=PreviewFirestoreAdapter(db)
        real_pub_gw._publish(pw,uid,job,digest,lambda:datetime(2026,12,20,0,0,8,tzinfo=timezone.utc),
                             creator_enrollment=True,direct_credit_projection=True,direct_expert_image_projection=True)
        aid=expert_asset_token("expert",pub,db.rows[(EXP_MEDIA,pub)].fields["publishedAt"].value)
        if admit:
            self.assertTrue(producer.publish_verified_png(db,uid=uid,job=job,digest=digest))
        return owner,pub,aid

    def test_06e_real_native_two_accounts_terminal_assets_pages_signal(self):
        import firebase_expert_image_pages as pages
        from copy import deepcopy
        db=RealContractFirestore()
        self._mount_app(db)
        with patch.dict(os.environ,ENV_DIRECT,clear=True):
            app=create_app()
            for nonce,auth in ((NONCE_ALPHA,"token-alpha"),(NONCE_BETA,"token-beta")):
                self.assertEqual(wsgi_call(app,"/api/expert/v2/regular/slots/1/finalize","POST",
                    {"candidateNonce":nonce,"deliveryReceipt":1},auth="Bearer "+auth)[0],"200 OK")
        regular_ids={row.fields["uid"]:key[1] for key,row in db.rows.items() if key[0]==BINDINGS}
        regular_a,regular_b=regular_ids[UID_ALPHA],regular_ids[UID_BETA]
        a_owner,a_pub,a=self._native_producer_publish(db,UID_ALPHA,"a"*64)
        b_owner,b_pub,b=self._native_producer_publish(db,UID_BETA,"b"*64)
        a2_owner,a2_pub,a2=self._native_producer_publish(db,UID_ALPHA,"c"*64)
        before=deepcopy(db.rows)
        self.assertEqual(real_vav.change_visibility(db,verified_uid=UID_ALPHA,email_verified=True,hidden=True,expected_revision=0),
                         {"state":"hidden","revision":1})
        self.assertEqual(real_vav.change_visibility(db,verified_uid=UID_ALPHA,email_verified=True,hidden=False,expected_revision=1),
                         {"state":"visible","revision":2})
        for key in ((EXP_ASSETS,a),(EXP_ASSET_BINDINGS,a),(EXP_CREDITS,a),(EXP_CREDIT_BINDINGS,a),
                    (EXP_OWNER_CREDITS,a_owner),pages.CURRENT,(pages.PAGES,"latest")):
            self.assertEqual(db.rows[key],before[key])
        foreign_keys=[(EXP_ASSETS,b),(EXP_ASSET_BINDINGS,b),(EXP_CREDITS,b),(EXP_CREDIT_BINDINGS,b),
                      (EXP_OWNER_CREDITS,b_owner),("expertGalleryDirectProjection",b_pub),
                      (ADMISSIONS,regular_b),(ASSETS,regular_b),(BINDINGS,regular_b)]
        foreign=deepcopy({key:db.rows[key] for key in foreign_keys})
        self._seed_erasure_consent(db,UID_ALPHA)
        rev=db.rows[SIGNAL].fields["revision"]
        n=len(db.commits)
        self.assertEqual(retire_owner_all_public_projections(db,UID_ALPHA,enabled=True),"accepted")
        self.assertEqual(len(db.commits),n+1)
        self.assertEqual(db.rows[SIGNAL].fields["revision"],rev+1)
        for aid,pub in ((a,a_pub),(a2,a2_pub)):
            for collection in (EXP_ASSETS,EXP_ASSET_BINDINGS,EXP_CREDITS,EXP_CREDIT_BINDINGS):
                self.assertEqual(db.rows[(collection,aid)].fields,{"schema":1,"id":aid,"state":"retired"})
            self.assertEqual(db.rows[("expertGalleryDirectProjection",pub)].fields,{"schema":1,"state":"retired"})
        self.assertEqual({key:db.rows[key] for key in foreign_keys},foreign)
        self.assertEqual(db.rows[(ADMISSIONS,regular_a)].fields["visibility"],"retired")
        self.assertEqual(db.rows[(ASSETS,regular_a)].fields,{"schema":1,"id":regular_a,"state":"retired"})
        self.assertEqual(db.transact(lambda tx:(read_page_ids(db,tx),[]),read_only=True),([regular_b],False))
        current=db.rows[pages.CURRENT].fields
        self.assertEqual(current["unrelated"],"retain")
        self.assertEqual(pages._ordered_pages(db,"fixture",current["expertImagePageRevision"]),[b])
        self.assertEqual(current["expertImagePageRevision"],pages.plan_pages([b])[0])
        self.assertEqual(db.rows[(EXP_OWNER_CREDITS,a_owner)].fields["ids"],[])
        self.assertEqual(retire_owner_all_public_projections(db,UID_ALPHA,enabled=True),"accepted")
        self.assertEqual(len(db.commits),n+1)

    def test_06f_pending_native_withdraw_no_asset_or_page_signal(self):
        import firebase_expert_image_pages as pages
        db=RealContractFirestore()
        owner,pub,aid=self._native_producer_publish(db,UID_ALPHA,"d"*64,admit=False)
        root=db.rows[pages.CURRENT]
        real_pub_gw._withdraw(PreviewFirestoreAdapter(db),UID_ALPHA,"d"*64,direct_credit_projection=True)
        self.assertEqual(db.rows[("expertGalleryDirectProjection",pub)].fields,{"schema":1,"state":"retired"})
        for collection in (EXP_ASSETS,EXP_ASSET_BINDINGS,EXP_CREDITS,EXP_CREDIT_BINDINGS):
            self.assertNotIn((collection,aid),db.rows)
        self.assertEqual(db.rows[pages.CURRENT],root)
        self.assertNotIn(SIGNAL,db.rows)

    def test_06g_actual_native_rollover_withdraw_and_conflicting_receipt_atomic(self):
        import firebase_expert_image_pages as pages
        from copy import deepcopy
        db=RealContractFirestore()
        # 26 actual native commits/projectors produce a real second page.
        for i in range(26):
            uid=UID_ALPHA if i==0 else UID_BETA
            owner,pub,aid=self._native_producer_publish(db,uid,f"{i+1:064x}")
            if i==0:
                target_pub,target_id=pub,aid
        before=deepcopy(db.rows)
        old_revision=before[pages.CURRENT].fields["expertImagePageRevision"]
        old_ids=pages._ordered_pages(db,"fixture",old_revision)
        self.assertEqual(len(old_ids),26)
        old_tail=before[(pages.PAGES,"latest")].fields["next"]
        self.assertIsNotNone(old_tail)
        # A wrong/absent intent for the same active image may not be called legacy.
        intent=before[("expertGalleryDirectProjection",target_pub)]
        del db.rows[("expertGalleryDirectProjection",target_pub)]
        broken=deepcopy(db.rows)
        with self.assertRaises(Exception):
            real_pub_gw._withdraw(PreviewFirestoreAdapter(db),UID_ALPHA,f"{1:064x}",direct_credit_projection=True)
        self.assertEqual(db.rows,broken)
        db.rows[("expertGalleryDirectProjection",target_pub)]=intent
        n=len(db.commits)
        signal=db.rows[SIGNAL].fields["revision"]
        real_pub_gw._withdraw(PreviewFirestoreAdapter(db),UID_ALPHA,f"{1:064x}",direct_credit_projection=True)
        self.assertEqual(len(db.commits),n+1)
        self.assertEqual(db.rows[SIGNAL].fields["revision"],signal+1)
        self.assertEqual(db.rows[(pages.PAGES,old_tail)].fields,{"schema":1,"state":"retired"})
        self.assertEqual(db.rows[(pages.RECEIPTS,old_tail)].fields,{"schema":1,"state":"retired"})
        self.assertNotIn(None,db.commits[-1].values())
        current=db.rows[pages.CURRENT].fields["expertImagePageRevision"]
        self.assertEqual(pages._ordered_pages(db,"fixture",current),[x for x in old_ids if x!=target_id])
        self.assertEqual(db.rows[(EXP_ASSETS,target_id)].fields,{"schema":1,"id":target_id,"state":"retired"})
        real_pub_gw._withdraw(PreviewFirestoreAdapter(db),UID_ALPHA,f"{1:064x}",direct_credit_projection=True)
        self.assertEqual(len(db.commits),n+1)

    def test_06h_max_capacity_exact_progress_and_corrupt_index_fail_closed(self):
        import firebase_expert_image_pages as pages
        import expert_credit_projection as credit
        from copy import deepcopy
        db=RealContractFirestore()
        # Real native producer: all 100 available owner slots, plus another owner.
        owner_ids=[]
        for j in range(100):
            owner,pub,aid=self._native_producer_publish(db,UID_ALPHA,f"{j+1:064x}")
            owner_ids.append(aid)
        foreign_owner,foreign_pub,foreign=self._native_producer_publish(db,UID_BETA,"f"*64)
        index_key=(EXP_OWNER_CREDITS,owner)
        tracked=sorted(owner_ids)
        self.assertEqual(db.rows[index_key].fields["ids"],tracked)
        op_col,op_key,receipt=self._seed_erasure_consent(db,UID_ALPHA)
        missing=(EXP_CREDITS,tracked[-1])
        saved=db.rows.pop(missing)
        broken=deepcopy(db.rows)
        self.assertEqual(retire_owner_all_public_projections(db,UID_ALPHA,enabled=True),"pending")
        self.assertEqual(db.rows,broken)
        db.rows[missing]=saved
        # A listed both-absent pair may not be removed as if retired.
        bind_key=(EXP_CREDIT_BINDINGS,tracked[-1])
        saved_pair=(db.rows.pop(missing),db.rows.pop(bind_key))
        broken=deepcopy(db.rows)
        self.assertEqual(retire_owner_all_public_projections(db,UID_ALPHA,enabled=True),"pending")
        self.assertEqual(db.rows,broken)
        db.rows[missing],db.rows[bind_key]=saved_pair
        n=len(db.commits)
        signal=db.rows[SIGNAL].fields["revision"]
        self.assertEqual(retire_owner_all_public_projections(db,UID_ALPHA,enabled=True),"pending")
        self.assertEqual(len(db.commits),n+1)
        self.assertLessEqual(len(db.commits[-1]),150)
        self.assertEqual(db.rows[index_key].fields["ids"],tracked[8:])
        progress_keys=[k for k in db.rows if k[0]==credit.OWNER_RETIREMENT_PROGRESS]
        self.assertEqual(len(progress_keys),1)
        key=progress_keys[0]
        self.assertEqual(db.rows[key].fields["retired"],8)
        self.assertEqual(db.rows[key].fields["remaining"],tracked[8:])
        self.assertEqual(db.rows[key].fields["clientReceiptSha256"],sha256(receipt.encode("ascii")).hexdigest())
        self.assertEqual(db.rows[key].fields["state"],"pending")
        # No progress with revoked consent; restore exact original operation.
        op=db.rows.pop((op_col,op_key))
        paused=deepcopy(db.rows)
        self.assertEqual(retire_owner_all_public_projections(db,UID_ALPHA,enabled=True),"pending")
        self.assertEqual(db.rows,paused)
        db.rows[(op_col,op_key)]=op
        # Wrong index mutation cannot be silently accepted on retry.
        old_index=db.rows[index_key]
        db.rows[index_key]=Document(AT,{"schema":1,"ids":tracked[9:]})
        broken=deepcopy(db.rows)
        self.assertEqual(retire_owner_all_public_projections(db,UID_ALPHA,enabled=True),"pending")
        self.assertEqual(db.rows,broken)
        db.rows[index_key]=old_index
        # Explicit identical calls resume, not an internal scheduler or scan.
        for j in range(12):
            result=retire_owner_all_public_projections(db,UID_ALPHA,enabled=True)
            self.assertEqual(result,"accepted" if j==11 else "pending")
            self.assertLessEqual(len(db.commits[-1]),150)
        self.assertEqual(len(db.commits),n+13)
        self.assertEqual(db.rows[SIGNAL].fields["revision"],signal+13)
        self.assertEqual(db.rows[key].fields["retired"],100)
        self.assertEqual(db.rows[key].fields["state"],"complete")
        self.assertFalse(db.rows[key].fields["remaining"])
        self.assertEqual(db.rows[index_key].fields["ids"],[])
        current=db.rows[pages.CURRENT].fields["expertImagePageRevision"]
        self.assertEqual(pages._ordered_pages(db,"fixture",current),[foreign])
        self.assertEqual(db.rows[(EXP_OWNER_CREDITS,foreign_owner)].fields["ids"],[foreign])
        self.assertEqual(retire_owner_all_public_projections(db,UID_ALPHA,enabled=True),"accepted")
        self.assertEqual(len(db.commits),n+13)

    def test_06i_exact_nine_recovery_missing_progress_and_replaced_receipt(self):
        import expert_credit_projection as credit
        from copy import deepcopy
        db=RealContractFirestore()
        for j in range(9):
            owner,pub,aid=self._native_producer_publish(db,UID_ALPHA,f"{j+1:064x}")
        op_col,op_key,original_receipt=self._seed_erasure_consent(db,UID_ALPHA)
        before=deepcopy(db.rows)
        # Bare legacy UID cannot authorize a new anchor. A retry may not start one.
        self.assertEqual(real_retire_owner_all_public_projections(db,UID_ALPHA,enabled=True),"pending")
        self.assertEqual(retire_owner_all_public_projections(db,UID_ALPHA,enabled=True,allow_create_anchor=False),"pending")
        self.assertEqual(db.rows,before)
        self.assertEqual(retire_owner_all_public_projections(db,UID_ALPHA,enabled=True),"pending")
        (progress_key,)=tuple(k for k in db.rows if k[0]==credit.OWNER_RETIREMENT_PROGRESS)
        (anchor_key,)=tuple(k for k in db.rows if k[0]==credit.OWNER_RETIREMENT_ANCHOR)
        progress=db.rows[progress_key]
        anchor=db.rows[anchor_key]
        self.assertEqual((progress.fields["total"],progress.fields["retired"]),(9,8))
        self.assertEqual(anchor.fields["total"],9)
        del db.rows[progress_key]
        broken=deepcopy(db.rows)
        # The exact demonstrated V4 bug: repeated invocation must NOT create
        # total=1/retired=1. Even an old duplicate initial authorization fails.
        for initial in (False,True):
            self.assertEqual(retire_owner_all_public_projections(db,UID_ALPHA,enabled=True,allow_create_anchor=initial),"pending")
            self.assertEqual(db.rows,broken)
        db.rows[progress_key]=progress
        del db.rows[anchor_key]
        broken=deepcopy(db.rows)
        self.assertEqual(retire_owner_all_public_projections(db,UID_ALPHA,enabled=True),"pending")
        self.assertEqual(db.rows,broken)
        db.rows[anchor_key]=anchor
        # Replacement valid native operation under same UID/generation.
        old_op=db.rows[(op_col,op_key)]
        next_receipt="b"*64
        db.rows[(op_col,op_key)]=Document(AT,old_op.fields|{"clientReceipt":next_receipt})
        db.rows[("communityAccountErasureClientReceipts",next_receipt)]=Document(AT,{"state":"in_process"})
        broken=deepcopy(db.rows)
        self.assertEqual(retire_owner_all_public_projections(db,UID_ALPHA,enabled=True),"pending")
        self.assertEqual(db.rows,broken)
        # Even if caller pins the replacement receipt, the create-once
        # generation anchor cannot silently start a second operation.
        self.assertEqual(real_retire_owner_all_public_projections(db,UID_ALPHA,enabled=True,
            expected_client_receipt=next_receipt,expected_requested_at=Timestamp(AT),expected_generation=1740000000000,
            allow_create_anchor=True),"pending")
        self.assertEqual(db.rows,broken)
        db.rows[(op_col,op_key)]=old_op
        del db.rows[("communityAccountErasureClientReceipts",next_receipt)]
        self.assertEqual(retire_owner_all_public_projections(db,UID_ALPHA,enabled=True,allow_create_anchor=False),"accepted")
        self.assertEqual(db.rows[anchor_key],anchor)
        self.assertEqual((db.rows[progress_key].fields["total"],db.rows[progress_key].fields["retired"]),(9,9))

    def test_06j_zero_inventory_durable_complete_and_retry_no_write(self):
        import expert_credit_projection as credit
        db=RealContractFirestore()
        self._seed_erasure_consent(db,UID_ALPHA)
        self.assertEqual(retire_owner_all_public_projections(db,UID_ALPHA,enabled=True),"accepted")
        self.assertEqual(len(db.commits),1)
        (progress_key,)=tuple(k for k in db.rows if k[0]==credit.OWNER_RETIREMENT_PROGRESS)
        (anchor_key,)=tuple(k for k in db.rows if k[0]==credit.OWNER_RETIREMENT_ANCHOR)
        self.assertEqual((db.rows[progress_key].fields["total"],db.rows[progress_key].fields["retired"],
                          db.rows[progress_key].fields["state"]),(0,0,"complete"))
        self.assertEqual(db.rows[anchor_key].fields["total"],0)
        self.assertNotIn(SIGNAL,db.rows)
        self.assertEqual(retire_owner_all_public_projections(db,UID_ALPHA,enabled=True,allow_create_anchor=False),"accepted")
        self.assertEqual(len(db.commits),1)

    def test_06k_native_credit_exact_asset_identity(self):
        db=RealContractFirestore()
        owner,pub,aid=self._native_producer_publish(db,UID_ALPHA,"a"*64)
        self.assertEqual(aid,expert_credit_asset_id(pub,db.rows[(EXP_MEDIA,pub)].fields["publishedAt"]))
        keys=[(k,aid) for k in (EXP_ASSETS,EXP_ASSET_BINDINGS,EXP_CREDITS,EXP_CREDIT_BINDINGS)]
        self.assertEqual(len({db.rows[k].version for k in keys}),1)
        self.assertEqual(db.rows[(EXP_CREDIT_BINDINGS,aid)].fields["id"],aid)
        self.assertEqual(db.rows[(EXP_OWNER_CREDITS,owner)].fields["ids"],[aid])
        self.assertEqual([k for k in db.rows if k[0]==EXP_CREDITS],[(EXP_CREDITS,aid)])

    def test_06l_retired_credit_only_and_legacy_writer_deny(self):
        from datetime import datetime, timezone
        from copy import deepcopy
        import expert_credit_projection as credit
        import firebase_expert_image_pages as pages
        db=RealContractFirestore()
        db.set_config(**{EXP_CREDIT_FEATURE:True,EXP_CREDIT_READY:True})
        owner,ident,pub,digest=self._seed_expert_ready_job(db,UID_ALPHA,"a"*64,_render_png("blue"))
        n=len(db.commits);before=deepcopy(db.rows)
        with self.assertRaises(credit.Unavailable):
            real_pub_gw._publish(PreviewFirestoreAdapter(db),UID_ALPHA,"a"*64,digest,
                lambda:datetime(2026,12,20,0,10,tzinfo=timezone.utc),creator_enrollment=True,direct_credit_projection=True)
        self.assertEqual(db.rows,before);self.assertEqual(len(db.commits),n)
        with self.assertRaises(ValueError):
            real_pub_gw.make_publication_wsgi(PreviewFirestoreAdapter(db),lambda _:None,direct_credit_projection=True)
        with self.assertRaises(pages.Unavailable):
            pages.add_verified_expert_png(db,pub,digest,apply=True)
        self.assertEqual(db.rows,before);self.assertEqual(len(db.commits),n)

    def test_06m_legacy_positive_plan_never_writes(self):
        from copy import deepcopy
        import firebase_expert_image_pages as pages
        db=RealContractFirestore()
        owner,pub,aid=self._native_producer_publish(db,UID_ALPHA,"a"*64,admit=False)
        digest=db.rows[(EXP_MEDIA,pub)].fields["sha256"]
        n=len(db.commits);before=deepcopy(db.rows)
        self.assertEqual(pages.add_verified_expert_png(db,pub,digest,apply=False),{"changed":True,"count":1})
        self.assertEqual(db.rows,before);self.assertEqual(len(db.commits),n)
        with self.assertRaises(pages.Unavailable):
            pages.add_verified_expert_png(db,pub,digest,apply=True)
        self.assertEqual(db.rows,before);self.assertEqual(len(db.commits),n)

    def test_06n_update_only_page_transition_reuses_exact_tombstones(self):
        import firebase_expert_image_pages as p
        db=RealContractFirestore()
        ids=[f"{n+1:064x}" for n in range(26)]
        revision, old=p.plan_pages(ids)
        for key,page in old.items():
            db.rows[(p.PAGES,key)]=Document(AT,page)
            db.rows[(p.RECEIPTS,key)]=Document(AT,{"revision":revision,"page":page})
        tail=next(k for k in old if k!="latest")
        tomb={"schema":1,"state":"retired"}
        def change(before,after):
            def plan(tx):
                rev,writes=p.prepare_page_transition(db,tx,before,after)
                self.assertTrue(all("delete" not in w and "updateMask" not in w for w in writes))
                return rev,writes
            rev=db.transact(plan)
            self.assertEqual(p._ordered_pages(db,"fixture",rev),after)
        extra=[f"{27:064x}",*ids]
        change(ids,extra)
        self.assertEqual(db.rows[(p.PAGES,tail)].fields,tomb)
        self.assertEqual(db.rows[(p.RECEIPTS,tail)].fields,tomb)
        change(extra,ids)
        self.assertEqual(db.rows[(p.PAGES,tail)].fields,old[tail])
        change(ids,ids[:25])
        db.rows[(p.RECEIPTS,tail)]=Document(AT,tomb|{"extra":True})
        with self.assertRaises(p.Unavailable): p.prepare_page_transition(db,"fixture",ids[:25],ids)

    def test_06o_pending_membership_atomic_and_peer_independent(self):
        import expert_image_postcommit as p
        db=RealContractFirestore()
        owner,pub,aid=self._native_producer_publish(db,UID_ALPHA,"a"*64,admit=False)
        self.assertEqual(db.rows[(p.OWNER_PENDING,owner)].fields,{"schema":1,"ids":[pub]})
        digest=db.rows[(EXP_MEDIA,pub)].fields["sha256"]
        self.assertTrue(p.publish_verified_png(db,uid=UID_ALPHA,job="a"*64,digest=digest))
        self.assertEqual(db.rows[(p.OWNER_PENDING,owner)].fields,{"schema":1,"ids":[]})
        n=len(db.commits)
        self.assertTrue(p.publish_verified_png(db,uid=UID_ALPHA,job="a"*64,digest=digest,verify_only=True))
        self.assertEqual(len(db.commits),n)
        owner,pub2,aid2=self._native_producer_publish(db,UID_ALPHA,"b"*64,admit=False)
        peer,pub3,aid3=self._native_producer_publish(db,UID_BETA,"c"*64,admit=False)
        before=db.rows[(p.OWNER_PENDING,peer)]
        real_pub_gw._withdraw(PreviewFirestoreAdapter(db),UID_ALPHA,"b"*64,direct_credit_projection=True)
        self.assertEqual(db.rows[(p.OWNER_PENDING,owner)].fields,{"schema":1,"ids":[]})
        self.assertEqual(db.rows[(p.OWNER_PENDING,peer)],before)
        self.assertEqual(db.rows[(p.INTENTS,pub2)].fields,{"schema":1,"state":"retired"})

    def test_06p_bounded_pending_erasure_and_foreign_denial(self):
        import expert_image_postcommit as p
        from copy import deepcopy
        db=RealContractFirestore();ids=[]
        for i in range(9):
            owner,pub,aid=self._native_producer_publish(db,UID_ALPHA,f"{i+1:064x}",admit=False)
            ids.append(pub)
        peer,peer_pub,_=self._native_producer_publish(db,UID_BETA,"a"*64,admit=False)
        self._seed_erasure_consent(db,UID_ALPHA)
        before=deepcopy(db.rows)
        self.assertEqual(retire_owner_all_public_projections(db,UID_ALPHA,enabled=True,allow_create_anchor=False),"pending")
        self.assertEqual(db.rows,before)
        self.assertEqual(retire_owner_all_public_projections(db,UID_ALPHA,enabled=True),"pending")
        self.assertEqual(len(db.rows[(p.OWNER_PENDING,owner)].fields["ids"]),1)
        self.assertEqual(retire_owner_all_public_projections(db,UID_ALPHA,enabled=True,allow_create_anchor=False),"accepted")
        self.assertEqual(db.rows[(p.OWNER_PENDING,owner)].fields["ids"],[])
        self.assertTrue(all(db.rows[(p.INTENTS,x)].fields=={"schema":1,"state":"retired"} for x in ids))
        self.assertEqual(db.rows[(p.OWNER_PENDING,peer)].fields,{"schema":1,"ids":[peer_pub]})
        n=len(db.commits)
        self.assertEqual(retire_owner_all_public_projections(db,UID_ALPHA,enabled=True,allow_create_anchor=False),"accepted")
        self.assertEqual(len(db.commits),n)
        db2=RealContractFirestore()
        owner,pub,_=self._native_producer_publish(db2,UID_ALPHA,"b"*64,admit=False)
        peer,q,_=self._native_producer_publish(db2,UID_BETA,"c"*64,admit=False)
        db2.rows[(p.OWNER_PENDING,owner)]=Document(AT,{"schema":1,"ids":sorted([pub,q])})
        self._seed_erasure_consent(db2,UID_ALPHA)
        before=deepcopy(db2.rows)
        self.assertEqual(retire_owner_all_public_projections(db2,UID_ALPHA,enabled=True),"pending")
        self.assertEqual(db2.rows,before)

    def test_06q_legacy_single_page_normalization(self):
        import firebase_expert_image_pages as p
        from copy import deepcopy
        outer = self
        class LegacyDb(RealContractFirestore):
            def request(self,method,suffix,body):
                outer.assertEqual((method,suffix,body['transaction']),('POST',':runQuery','fixture'))
                q=body['structuredQuery']
                outer.assertEqual(q['limit'],2)
                outer.assertEqual(q['select'],{'fields':[{'fieldPath':'__name__'}]})
                collection=q['from'][0]['collectionId']
                return [{'document':{'name':self.path(k)},'readTime':AT}
                        for k in sorted(self.rows) if k[0]==collection][:2]
        class NoRead:
            prefix=p.PREFIX
            def read(self,*args,**kwargs):
                raise AssertionError("No read without a transaction")
            def request(self,*args,**kwargs):
                raise AssertionError("No request without a transaction")
        db=LegacyDb();ids=[f'{n+1:064x}' for n in range(3)]
        new,pages=p.plan_pages(ids);old='f'*64;page=pages['latest']
        for missing_tx in (None,""):
            with self.assertRaises(p.Unavailable):
                p.prepare_legacy_single_page_normalization(NoRead(),missing_tx,
                    expected_revision=old,expected_ids=ids,enabled=True)
            with self.assertRaises(p.Unavailable):
                p.prepare_page_transition(NoRead(),missing_tx,ids,ids)
        db.rows[p.CURRENT]=Document(AT,{'enabled':True,'expertImagePageRevision':old,'other':'retain'})
        db.rows[(p.PAGES,'latest')]=Document(AT,page)
        db.rows[(p.RECEIPTS,'latest')]=Document(AT,{'revision':old,'page':page})
        before=deepcopy(db.rows)
        for args in ({'expected_revision':old,'expected_ids':ids},
                     {'expected_revision':'a'*64,'expected_ids':ids,'enabled':True},
                     {'expected_revision':old,'expected_ids':ids[::-1],'enabled':True}):
            with self.assertRaises(p.Unavailable):
                p.prepare_legacy_single_page_normalization(db,'fixture',**args)
        self.assertEqual(db.rows,before)
        db.rows[(p.PAGES,'extra')]=Document(AT,page)
        with self.assertRaises(p.Unavailable):
            p.prepare_legacy_single_page_normalization(db,'fixture',expected_revision=old,expected_ids=ids,enabled=True)
        del db.rows[(p.PAGES,'extra')]
        self.assertEqual(db.transact(lambda tx:p.prepare_legacy_single_page_normalization(db,tx,
            expected_revision=old,expected_ids=ids,enabled=True)),new)
        self.assertEqual(db.rows[p.CURRENT].fields,{'enabled':True,'expertImagePageRevision':new,'other':'retain'})
        self.assertEqual(p._ordered_pages(db,'fixture',new),ids)

    def test_06r_exact_legacy_origin_migration_and_terminal_retirement(self):
        from datetime import datetime, timezone
        from copy import deepcopy
        import expert_credit_projection as c
        import firebase_expert_image_pages as p
        outer=self
        class LegacyDb(RealContractFirestore):
            def request(self,method,endpoint,body=None):
                q=body.get("structuredQuery",{})
                if "where" in q:
                    return super().request(method,endpoint,body)
                outer.assertEqual((method,endpoint,body["transaction"]),("POST",":runQuery","fixture"))
                outer.assertEqual(q["select"],{"fields":[{"fieldPath":"__name__"}]})
                collection=q["from"][0]["collectionId"]
                rows=[{"document":{"name":self.path(k)},"readTime":AT}
                      for k in sorted(self.rows) if k[0]==collection][:q["limit"]]
                return rows or [{"readTime":AT}]
        db=LegacyDb(); manifest=[]; owners=[]
        for i,uid in enumerate((UID_ALPHA,UID_BETA,UID_ALPHA)):
            job=f"{i+1:064x}"
            owner,ident,pub,digest=self._seed_expert_ready_job(db,uid,job,_render_png("cyan"))
            db.set_config(**{EXP_CREDIT_FEATURE:False,EXP_CREDIT_READY:False})
            real_pub_gw._publish(PreviewFirestoreAdapter(db),uid,job,digest,
                lambda:datetime(2026,12,20,0,10,tzinfo=timezone.utc),creator_enrollment=True,direct_credit_projection=True)
            opaque,asset,binding,_=p._proven_asset(db,"fixture",pub,digest)
            media=db.rows[(EXP_MEDIA,pub)]
            db.rows[(EXP_ASSETS,opaque)]=Document(media.version,asset)
            db.rows[(EXP_ASSET_BINDINGS,opaque)]=Document(media.version,binding)
            manifest.append({"id":opaque,"publicationId":pub,"sha256":digest,"assetVersion":media.version,
                "bindingVersion":media.version,"mediaVersion":media.version})
            owners.append(owner)
        ids=[x["id"] for x in manifest];rev,pages=p.plan_pages(ids);old="f"*64
        db.rows[p.CURRENT]=Document(AT,{"enabled":True,"expertImagePageRevision":old})
        db.rows[(p.PAGES,"latest")]=Document(AT,pages["latest"])
        db.rows[(p.RECEIPTS,"latest")]=Document(AT,{"revision":old,"page":pages["latest"]})
        before=deepcopy(db.rows)
        with self.assertRaises(c.Unavailable):
            c.prepare_legacy_expert_origins(db,"fixture",expected_revision=old,expected_manifest=manifest)
        bad=deepcopy(manifest);bad[0]["assetVersion"]=AT
        with self.assertRaises(c.Unavailable):
            c.prepare_legacy_expert_origins(db,"fixture",expected_revision=old,expected_manifest=bad,enabled=True)
        self.assertEqual(db.rows,before)
        db.rows[(c.LEGACY_ORIGINS,"a"*64)]=Document(AT,{"schema":1,"state":"retired"})
        extra_before=deepcopy(db.rows)
        with self.assertRaises(c.Unavailable):
            c.prepare_legacy_expert_origins(db,"fixture",expected_revision=old,expected_manifest=manifest,enabled=True)
        self.assertEqual(db.rows,extra_before)
        del db.rows[(c.LEGACY_ORIGINS,"a"*64)]
        marker=("communityVectorOwnerVisibility",UID_ALPHA)
        self.assertNotIn(marker,db.rows)
        db.rows[marker]=Document(AT,{"state":"visible"})
        visibility_before=deepcopy(db.rows)
        with self.assertRaises(c.Unavailable):
            c.prepare_legacy_expert_origins(db,"fixture",expected_revision=old,expected_manifest=manifest,enabled=True)
        self.assertEqual(db.rows,visibility_before)
        del db.rows[marker]
        self.assertEqual(db.transact(lambda tx:c.prepare_legacy_expert_origins(db,tx,
            expected_revision=old,expected_manifest=manifest,enabled=True)),3)
        self.assertTrue(all(db.rows[(c.LEGACY_ORIGINS,x)].version==db.rows[(c.CREDITS,x)].version==
                            db.rows[(c.CREDIT_BINDINGS,x)].version for x in ids))
        self.assertEqual(db.rows[(c.OWNER_CREDITS,owners[0])].fields["ids"],sorted([ids[0],ids[2]]))
        self.assertEqual(db.rows[(c.OWNER_CREDITS,owners[1])].fields["ids"],[ids[1]])
        migrated=deepcopy(db.rows)
        with self.assertRaises(c.Unavailable):
            c.prepare_legacy_expert_origins(db,"fixture",expected_revision=old,expected_manifest=manifest,enabled=True)
        self.assertEqual(db.rows,migrated)
        self.assertEqual(db.transact(lambda tx:p.prepare_legacy_single_page_normalization(db,tx,
            expected_revision=old,expected_ids=ids,enabled=True)),rev)
        real_pub_gw._withdraw(PreviewFirestoreAdapter(db),UID_ALPHA,f"{1:064x}",direct_credit_projection=True)
        tomb={"schema":1,"id":ids[0],"state":"retired"}
        self.assertTrue(all(db.rows[(k,ids[0])].fields==tomb for k in
            (c.ASSETS,c.ASSET_BINDINGS,c.CREDITS,c.CREDIT_BINDINGS,c.LEGACY_ORIGINS)))
        self.assertEqual(p._ordered_pages(db,"fixture",db.rows[p.CURRENT].fields["expertImagePageRevision"]),ids[1:])
        peer=deepcopy({k:db.rows[k] for k in ((c.ASSETS,ids[1]),(c.CREDIT_BINDINGS,ids[1]),(c.LEGACY_ORIGINS,ids[1]))})
        self._seed_erasure_consent(db,UID_ALPHA)
        self.assertEqual(retire_owner_all_public_projections(db,UID_ALPHA,enabled=True),"accepted")
        self.assertEqual(p._ordered_pages(db,"fixture",db.rows[p.CURRENT].fields["expertImagePageRevision"]),[ids[1]])
        self.assertEqual({k:db.rows[k] for k in peer},peer)

    def test_06s_active_image_credit_generic_mutation_denied(self):
        from datetime import datetime,timezone
        from copy import deepcopy
        import expert_credit_projection as c
        import firebase_expert_image_pages as p
        db=RealContractFirestore()
        owner,ident,pub,digest=self._seed_expert_ready_job(db,UID_ALPHA,"a"*64,_render_png("cyan"))
        db.set_config(**{EXP_CREDIT_FEATURE:False,EXP_CREDIT_READY:False})
        real_pub_gw._publish(PreviewFirestoreAdapter(db),UID_ALPHA,"a"*64,digest,
            lambda:datetime(2026,12,20,0,10,tzinfo=timezone.utc),creator_enrollment=True,direct_credit_projection=True)
        aid,asset,binding,_=p._proven_asset(db,"fixture",pub,digest);media=db.rows[(EXP_MEDIA,pub)]
        db.rows[(EXP_ASSETS,aid)]=Document(media.version,asset)
        db.rows[(EXP_ASSET_BINDINGS,aid)]=Document(media.version,binding)
        rev,pages=p.plan_pages([aid]);db.rows[p.CURRENT]=Document(AT,{"enabled":True,"expertImagePageRevision":rev})
        db.rows[(p.PAGES,"latest")]=Document(AT,pages["latest"])
        db.rows[(p.RECEIPTS,"latest")]=Document(AT,{"revision":rev,"page":pages["latest"]})
        db.set_config(**{EXP_CREDIT_FEATURE:True,EXP_CREDIT_READY:True})
        before=deepcopy(db.rows);n=len(db.commits)
        self.assertEqual(c.project_expert_credit(db,aid,enabled=True),"pending")
        self.assertEqual(db.rows,before);self.assertEqual(len(db.commits),n)
        db2=RealContractFirestore();_,_,aid2=self._seed_canonical_expert_credit(db2,UID_ALPHA,"b"*64)
        self.assertIn((EXP_CREDITS,aid2),db2.rows)
        db3=RealContractFirestore();_,_,aid3=self._native_producer_publish(db3,UID_ALPHA,"c"*64)
        before=deepcopy(db3.rows);n=len(db3.commits)
        self.assertEqual(c.project_expert_credit(db3,aid3,enabled=True),"accepted")
        self.assertEqual(db3.rows,before);self.assertEqual(len(db3.commits),n)

    def test_06t_native_gallery_erasure_mount_admission_and_exact_retry(self):
        from copy import deepcopy
        from time import monotonic
        import native_gallery_erasure as erasure
        import expert_image_postcommit as producer
        outer=self
        class ScopedDb(RealContractFirestore):
            guard=None
            def read(self,tx,*paths,require_complete=True,mask=None):
                if self.guard is not None and paths:
                    body={"transaction":tx,"documents":[self.path(p) for p in paths]}
                    if mask is not None: body["mask"]={"fieldPaths":mask}
                    outer.assertTrue(self.guard._gallery_erasure_operation("POST",":batchGet",body),paths)
                return super().read(tx,*paths,require_complete=require_complete,mask=mask)
            def _apply_writes(self,writes):
                if self.guard is not None:
                    outer.assertTrue(self.guard._gallery_erasure_operation("POST",":commit",{"transaction":"fixture","writes":writes}))
                return super()._apply_writes(writes)
        db=ScopedDb(); self._mount_app(db)
        for i in range(9): self._native_producer_publish(db,UID_ALPHA,f"{i+1:064x}",admit=False)
        owner=sha256(UID_ALPHA.encode()).hexdigest();self._seed_erasure_consent(db,UID_ALPHA)
        db.rows[("config","nativeAccountDeletion")]=Document(AT,erasure.CONTRACT)
        for key in (("communityVectorAccountVisibility",UID_ALPHA),("communityAccountVisibility",owner)):
            db.rows[key]=Document(AT,{"state":"erasing","revision":0})
        db.guard=Firestore(PROJECT,oauth_token=lambda:"never-used",gallery_erasure_uid=UID_ALPHA,
                           gallery_erasure_deadline=monotonic()+39)
        route="/api/expert/v2/account/erasure/gallery-retirement"
        before=deepcopy(db.rows)
        with patch.dict(os.environ,ENV_DIRECT,clear=True):
            self.assertEqual(wsgi_call(create_app(),route,auth="Bearer a.b.c")[0],"404 Not Found")
        self.assertEqual(db.rows,before)
        def verify(token):
            return {"sub":UID_ALPHA if token=="a.b.c" else UID_BETA,"email_verified":False,
                    "auth_time":1790000000,"iat":1790000000,"firebase":{}}
        def lookup(token):
            return {"users":[{"localId":UID_ALPHA,"createdAt":"1740000000000","disabled":False}]}
        flags=ENV_DIRECT|{"POINTIFY_RENDER_GALLERY_ERASURE_RETIREMENT_V1":"1"}
        with patch.dict(os.environ,flags,clear=True),patch("preview_mount.preview_claims",side_effect=verify),                 patch("generation_enrollment.account_lookup",return_value=lookup):
            app=create_app()
            self.assertEqual(wsgi_call(app,route,auth="Bearer malformed")[0],"401 Unauthorized")
            self.assertEqual(wsgi_call(app,route,auth="Bearer x.y.z")[0],"403 Forbidden")
            self.assertEqual(wsgi_call(app,route,body={"uid":UID_ALPHA},auth="Bearer a.b.c")[0],"400 Bad Request")
            self.assertEqual(db.rows,before)
            st,_,raw=wsgi_call(app,route,auth="Bearer a.b.c")
            self.assertEqual(st,"200 OK");self.assertEqual(json.loads(raw)["status"],"pending")
            key=native_erasure_operation_path(UID_ALPHA)[1]
            self.assertIn((erasure.ADMISSIONS,key),db.rows);self.assertNotIn((erasure.SEALS,key),db.rows)
            st,_,raw=wsgi_call(app,route,auth="Bearer a.b.c")
            self.assertEqual(st,"200 OK");self.assertEqual(json.loads(raw)["status"],"complete")
            self.assertEqual(json.loads(raw)["receiptSha256"],db.rows[(erasure.SEALS,key)].fields["clientReceiptSha256"])
            self.assertEqual(db.rows[(producer.OWNER_PENDING,owner)].fields["ids"],[])
            n=len(db.commits)
            self.assertEqual(json.loads(wsgi_call(app,route,auth="Bearer a.b.c")[2])["status"],"complete")
            self.assertEqual(len(db.commits),n)

    def test_06u_native_gallery_erasure_empty_generation_and_scope_negatives(self):
        from time import monotonic
        from copy import deepcopy
        import native_gallery_erasure as erasure
        import expert_credit_projection as credit
        import expert_image_postcommit as producer
        db=RealContractFirestore();owner=sha256(UID_ALPHA.encode()).hexdigest()
        self._seed_erasure_consent(db,UID_ALPHA)
        db.rows[("config","nativeAccountDeletion")]=Document(AT,erasure.CONTRACT)
        for key in (("communityVectorAccountVisibility",UID_ALPHA),("communityAccountVisibility",owner)):
            db.rows[key]=Document(AT,{"state":"erasing","revision":0})
        del db.rows[("communityAccountErasureAccountGenerations",UID_ALPHA)]
        args={"uid":UID_ALPHA,"verified_generation":1740000000000,"enabled":True}
        db.rows[(producer.OWNER_PENDING,owner)]=Document(AT,{"schema":1,"ids":["a"*64]})
        before=deepcopy(db.rows)
        with self.assertRaises(credit.Unavailable): erasure.retire_native_owner_gallery(db,**args)
        self.assertEqual(db.rows,before)
        del db.rows[(producer.OWNER_PENDING,owner)]
        self.assertEqual(erasure.retire_native_owner_gallery(db,**args)["status"],"complete")
        guard=Firestore(PROJECT,oauth_token=lambda:"never-used",gallery_erasure_uid=UID_ALPHA,gallery_erasure_deadline=monotonic()+39)
        a="a"*64
        def allowed(w): return guard._gallery_erasure_operation("POST",":commit",{"transaction":"t","writes":[w]})
        self.assertTrue(allowed(guard.write((EXP_ASSETS,a),{"schema":1,"id":a,"state":"retired"},version=AT)))
        self.assertFalse(allowed(guard.write((EXP_ASSETS,a),{"schema":1,"id":a,"state":"retired"},exists=False)))
        self.assertFalse(allowed(guard.write(("communityGalleryImagePages",a[:32]),{"schema":1,"state":"retired"},exists=False)))
        self.assertTrue(allowed(guard.write(("communityGalleryImagePages",a[:32]),{"schema":1,"state":"retired"},version=AT)))
        self.assertTrue(allowed(guard.write(("communityGalleryImagePages",a[:32]),{"schema":1,"ids":[a],"next":None},exists=False)))
        self.assertFalse(allowed(guard.write(("expertGalleryDirectProjection",a),{"schema":1,"state":"retired"},exists=False)))
        self.assertFalse(allowed(guard.write((EXP_OWNER_CREDITS,owner),{"schema":1,"ids":[]},exists=False)))
        self.assertFalse(allowed({"delete":guard.path((EXP_ASSETS,a))}))
        self.assertFalse(allowed(guard.write((EXP_MEDIA,a),{"state":"retired"},version=AT)))
        self.assertFalse(allowed(guard.write((EXP_ASSETS,a),{"schema":1,"id":a,"state":"retired","payload":b"x"},exists=False)))
        self.assertFalse(allowed(guard.write((EXP_OWNER_CREDITS,"b"*64),{"schema":1,"ids":[]},exists=False)))
        self.assertFalse(guard._gallery_erasure_operation("POST",":runQuery",{"transaction":"t"}))
        self.assertFalse(guard._gallery_erasure_operation("POST",":batchGet",{"transaction":"t","documents":[guard.path(("communityVectorAccountVisibility",UID_BETA))]}))

    def test_07_shared_signal_invariant_expert_first_regular_first_retries_and_overflow(self):
        """Rev3 HOLD-3: Expert-first creates signal while Regular ROOT absent -> Regular succeeds;
        Regular-first -> Expert -> Regular interop; retries idempotent; overflow & corrupt states fail closed."""
        from datetime import datetime, timezone
        clock = lambda: datetime(2026, 12, 20, 0, 10, 0, tzinfo=timezone.utc)

        # --- Scenario A: EXPERT FIRST (creates SIGNAL rev=1, Regular ROOT absent) -> REGULAR SUCCEEDS! ---
        db = RealContractFirestore()
        owner_key,pub_exp,aid_exp=self._seed_canonical_expert_credit(db,UID_ALPHA,"1"*64,color="purple")
        self.assertEqual(db.rows[SIGNAL].fields, {"schema": 1, "revision": 1})
        self.assertNotIn(ROOT, db.rows, "Regular ROOT MUST still be absent after Expert-first publish")

        # Now Regular publishes FIRST time against existing shared SIGNAL(1) and absent ROOT!
        self._mount_app(db)
        with patch.dict(os.environ, ENV_DIRECT, clear=True):
            app = create_app()
            fin = {"candidateNonce": NONCE_ALPHA, "deliveryReceipt": 1}
            st, _, body = wsgi_call(app, "/api/expert/v2/regular/slots/1/finalize", "POST", fin, auth="Bearer token-alpha")
            self.assertEqual((st, json.loads(body)), ("200 OK", {"status": "ready", "delivery": "accepted"}))
            self.assertEqual(db.rows[SIGNAL].fields, {"schema": 1, "revision": 2}, "Shared signal MUST advance 1 -> 2")
            self.assertIn(ROOT, db.rows, "Regular ROOT MUST now exist")
            self.assertEqual(len(db.rows[ROOT].fields["shards"]), 1)

            # Retry same finalize -> idempotent, SIGNAL stays at 2!
            st2, _, body2 = wsgi_call(app, "/api/expert/v2/regular/slots/1/finalize", "POST", fin, auth="Bearer token-alpha")
            self.assertEqual((st2, json.loads(body2)), ("200 OK", {"status": "ready", "delivery": "accepted"}))
            self.assertEqual(db.rows[SIGNAL].fields, {"schema": 1, "revision": 2})

        # --- Scenario B: REGULAR FIRST -> EXPERT -> REGULAR -> EXPERT ---
        db2 = RealContractFirestore()
        db2.set_config(**{EXP_CREDIT_FEATURE: True, EXP_CREDIT_READY: True})
        self._mount_app(db2)
        with patch.dict(os.environ, ENV_DIRECT, clear=True):
            app2 = create_app()
            st, _, _ = wsgi_call(app2, "/api/expert/v2/regular/slots/1/finalize", "POST", {"candidateNonce": NONCE_ALPHA, "deliveryReceipt": 1}, auth="Bearer token-alpha")
            self.assertEqual(st, "200 OK")
            self.assertEqual(db2.rows[SIGNAL].fields["revision"], 1)

            pw2 = PreviewFirestoreAdapter(db2)
            job2 = "2" * 64
            owner2,pub2,aid2=self._seed_canonical_expert_credit(db2,UID_ALPHA,job2,color="cyan")
            self.assertEqual(db2.rows[SIGNAL].fields["revision"], 2)

            # Second Regular user (Beta) publishes -> advances 2 -> 3
            st_b, _, _ = wsgi_call(app2, "/api/expert/v2/regular/slots/1/finalize", "POST", {"candidateNonce": NONCE_BETA, "deliveryReceipt": 1}, auth="Bearer token-beta")
            self.assertEqual(st_b, "200 OK")
            self.assertEqual(db2.rows[SIGNAL].fields["revision"], 3)

            # Expert withdraws -> advances 3 -> 4
            real_pub_gw._withdraw(pw2, UID_ALPHA, job2, direct_credit_projection=True)
            self.assertEqual(db2.rows[SIGNAL].fields["revision"], 4)

        # --- Scenario C: Overflow & Corrupt State Fail Closed ---
        # 1. MAX_REVISION overflow fails closed on BOTH Regular and Expert!
        db2.rows[SIGNAL] = Document("2026-12-20T00:00:50Z", {"schema": 1, "revision": MAX_REVISION})
        with self.assertRaises(real_fgv.Unavailable):
            prepare_direct_admission(
                db2, "fixture", "9" * 64, "regular", AT,
                {"stableId": "9" * 64, "visibility": "current", "pngSha256": sha256(b"p").hexdigest(), "profileSha256": sha256(b"r").hexdigest()},
                {"png": b"p", "profile": b"r"},
            )
        # 2. Corrupt state: Regular ROOT exists without SIGNAL -> fails closed!
        db3 = RealContractFirestore()
        db3.rows[ROOT] = Document(AT, {"schema": 1, "shards": []})
        with self.assertRaises(real_fgv.Unavailable):
            prepare_direct_admission(
                db3, "fixture", "9" * 64, "regular", AT,
                {"stableId": "9" * 64, "visibility": "current", "pngSha256": sha256(b"p").hexdigest(), "profileSha256": sha256(b"r").hexdigest()},
                {"png": b"p", "profile": b"r"},
            )
        # 3. Direct index shard overflow (>256 items in one 2-hex shard) fails closed without mutating state!
        db4 = RealContractFirestore()
        full_ids = [f"aa{i:062x}" for i in range(INDEX_CAPACITY)]
        db4.rows[ROOT] = Document(AT, {"schema": 1, "shards": ["aa"]})
        db4.rows[(INDEX, "aa")] = Document(AT, {"schema": 1, "ids": full_ids})
        with self.assertRaises(real_fgv.Unavailable):
            prepare_index(db4, "fixture", "aa" + "f" * 62, True)


if __name__ == "__main__":
    unittest.main()
