"""Synthetic real Regular mount + transactional pending revision replay; no network."""
from contextlib import redirect_stdout
from datetime import datetime, timezone
from hashlib import sha256
from io import BytesIO, StringIO
import json
import unittest
from types import SimpleNamespace
from unittest.mock import Mock, patch
from urllib.error import HTTPError

from PIL import Image

from creator_portfolio_enrollment import resolve_creator_enrollment
from firebase_gallery_vector import Unavailable as InvalidVector
from regular_committed_event import prepare_committed_regular_event
from firestore_server import Document, Firestore, Timestamp, decode_fields, fields, native_erasure_operation_path
from gallery_event_app_sender import DISPATCH, INSTALL, REPOSITORY, REPO_ID, _log_gallery_event_phase, make_gallery_event_sender
from publication_gateway import _publish
from preview_mount import BASE, PROJECT
from regular_firestore_contract import (
    VerifiedRegularOwner, prepare_regular_reconcile_delivery, read_trusted_regular_stable_asset_descriptor,
)
from regular_publication_mount import make_regular_wsgi

UID = "synthetic_owner"
NONCE = "d" * 64
AT = "2026-12-20T00:00:01Z"
CREATED = "2026-12-20T00:00:00Z"
HIDDEN = "2026-12-20T00:00:03Z"
INCARNATION = "1797724800:0"
ACTOR = VerifiedRegularOwner(UID, 1760000000, True)


def fixture_render(*_, **__):
    frame = Image.new("RGBA", (100, 100))
    frame.paste("white", (15, 12, 20, 26))
    stream = BytesIO()
    frame.save(stream, format="PNG")
    return stream.getvalue()


class FirestoreFixture:
    prefix = f"projects/{PROJECT}/databases/(default)/documents"
    path = Firestore.path
    write = Firestore.write
    marker = ("designs", UID + "_1")

    def __init__(self):
        stamp = Timestamp(AT)
        head = {"schema": 1, "operationId": NONCE, "committedAt": stamp}
        self.rows = {
            self.marker: Document(AT, {
                "ownerUid": UID, "slot": "1", "version": 1, "hasImage": False, "status": "published",
                "publishedAt": stamp, "updatedAt": stamp, "createdAt": Timestamp(CREATED),
                "pointer": {"shape": "Arrow", "fill": -1, "outline": -16777216, "size": 24,
                            "stroke": 1, "opacity": .9, "x": .25, "y": .3},
            }),
            ("regularGalleryHeads", UID + "_1"): Document(AT, head),
            ("regularGalleryOperations", NONCE): Document(AT, head | {"designId": UID + "_1", "action": "publish"}),
            ("communityAccountErasureAccountGenerations", UID): Document(AT, {"createdAtMs": 1740000000000}),
            ("config", "community"): Document(AT, {"enabled": True, "publicReadEnabled": True, "writesEnabled": True}),
        }
        self.commits = []
        self.reject_writes = False

    def read(self, tx, *paths, require_complete, mask=None):
        assert tx == "fixture" and require_complete
        rows = [self.rows.get(key) for key in paths]
        if mask is None:
            return rows
        return [None if row is None else Document(
            row.version, {key: value for key, value in row.fields.items() if key in mask},
        ) for row in rows]

    def transact(self, callback, *, read_only=False):
        value, writes = callback("fixture")
        if writes:
            assert not read_only
            if self.reject_writes:
                raise RuntimeError("synthetic transaction rejected")
            changes = {}
            for write in writes:
                row = write["update"]
                key = tuple(row["name"].split("/documents/", 1)[1].split("/", 1))
                current = self.rows.get(key)
                expected = {"exists": False} if current is None else {"updateTime": current.version}
                assert write["currentDocument"] == expected
                changes[key] = Document(
                    f"2026-12-20T00:00:04.{len(self.commits):03}Z", decode_fields(row["fields"]),
                )
            self.rows.update(changes)
            self.commits.append(changes)
        return value

    def hide(self):
        marker = self.rows[self.marker]
        self.rows[self.marker] = Document(HIDDEN, marker.fields | {
            "status": "hidden", "updatedAt": Timestamp(HIDDEN),
            "ownerManualHide": {"prior": "published", "generationMs": None,
                                "incarnation": Timestamp(CREATED), "hiddenAt": Timestamp(HIDDEN)},
        })


def skewed_first_publish_fixture():
    """Rules REQUEST_TIME fields and Firestore updateTime metadata are separate clocks."""
    db = FirestoreFixture()
    stamp = Timestamp("2026-12-20T00:00:01.123Z")
    version = "2026-12-20T00:00:01.123456Z"
    for path in (db.marker, ("regularGalleryHeads", UID + "_1"), ("regularGalleryOperations", NONCE)):
        row = db.rows[path]
        db.rows[path] = Document(version, {
            key: stamp if key in ("committedAt", "updatedAt", "publishedAt") else value
            for key, value in row.fields.items()
        })
    return db


def invoke(db, dispatch, action, *, claims=None, receipt=True, creator_enrollment=False, render=fixture_render,
           finalize_receipt=False, body_override=None, slot=1, reject_claims=False):
    default = {"sub": UID, "auth_time": ACTOR.auth_time_seconds, "email_verified": True}
    def verify(_):
        if reject_claims:
            raise ValueError("synthetic expired identity")
        return claims if claims is not None else default

    app = make_regular_wsgi(db, verify, render, post_commit_dispatch=dispatch,
                            creator_enrollment=creator_enrollment)
    data = {"candidateNonce": NONCE} if action == "finalize" else {"incarnation": INCARNATION}
    if (action == "reconcile" and receipt) or (action == "finalize" and finalize_receipt):
        data["deliveryReceipt"] = 1
    raw = json.dumps(data if body_override is None else body_override).encode()
    status = []
    body = b"".join(app({
        "PATH_INFO": BASE + f"regular/slots/{slot}/" + action, "REQUEST_METHOD": "POST",
        "CONTENT_TYPE": "application/json", "CONTENT_LENGTH": str(len(raw)),
        "HTTP_AUTHORIZATION": "Bearer fixture-id", "wsgi.input": BytesIO(raw),
    }, lambda value, _headers: status.append(value)))
    return status[0], json.loads(body)


class DurableRegularDeliveryTest(unittest.TestCase):
    def test_current_owner_first_receipt_recovery_is_exact_and_idempotent(self):
        db = skewed_first_publish_fixture()
        sender = Mock(return_value=False)
        renderer = Mock(side_effect=fixture_render)
        original = dict(db.rows)
        body = {"incarnation": INCARNATION, "deliveryReceipt": 1}
        status, reply = invoke(db, sender, "finalize", body_override=body, render=renderer)
        self.assertEqual((status, reply), ("200 OK", {"status": "ready", "delivery": "pending"}))
        binding, = (row for path, row in db.rows.items() if path[0] == "regularGalleryStableSlots")
        final_key = ("regularGalleryFinalOperations", binding.fields["operationId"])
        self.assertIn(final_key, db.rows)
        self.assertEqual({path: db.rows[path] for path in original}, original)
        sender.return_value = True
        self.assertEqual(invoke(db, sender, "finalize", body_override=body, render=renderer),
                         ("200 OK", {"status": "ready", "delivery": "accepted"}))
        self.assertEqual(renderer.call_count, 1)
        self.assertEqual(sender.call_count, 2)
        self.assertEqual(sum(path[0] == "regularGalleryFinalOperations" for path in db.rows), 1)
        self.assertEqual(sum(path[0] == "regularGalleryStableSlots" for path in db.rows), 1)
        self.assertEqual(invoke(db, sender, "finalize", body_override=body, render=renderer)[1]["delivery"], "accepted")
        self.assertEqual(sender.call_count, 2)
        self.assertNotIn(NONCE, repr(reply))
        self.assertNotIn(UID, repr(reply))

    def test_current_owner_recovery_rejects_inexact_source_without_side_effects(self):
        for fault in ("unknown-slot", "wrong-incarnation", "bad-incarnation", "both-selectors", "missing-delivery",
                      "foreign-owner", "expired-identity", "unverified-owner", "hidden", "newer-source",
                      "missing-head", "missing-operation", "wrong-operation", "wrong-design", "generation", "erasure"):
            with self.subTest(fault=fault):
                db = FirestoreFixture()
                sender, renderer = Mock(return_value=True), Mock(side_effect=fixture_render)
                body = {"incarnation": INCARNATION, "deliveryReceipt": 1}
                kwargs = {}
                expected = "409 Conflict"
                head = ("regularGalleryHeads", UID + "_1")
                receipt = ("regularGalleryOperations", NONCE)
                if fault == "unknown-slot":
                    kwargs["slot"] = 2
                elif fault == "wrong-incarnation":
                    body["incarnation"] = "1797724801:0"
                elif fault == "bad-incarnation":
                    body["incarnation"] = "1797724800:00"
                    expected = "400 Bad Request"
                elif fault == "both-selectors":
                    body["candidateNonce"] = NONCE
                    expected = "400 Bad Request"
                elif fault == "missing-delivery":
                    del body["deliveryReceipt"]
                    expected = "400 Bad Request"
                elif fault == "foreign-owner":
                    kwargs["claims"] = {"sub": "foreign_synthetic", "auth_time": ACTOR.auth_time_seconds, "email_verified": True}
                elif fault == "expired-identity":
                    kwargs["reject_claims"] = True
                    expected = "403 Forbidden"
                elif fault == "unverified-owner":
                    kwargs["claims"] = {"sub": UID, "auth_time": ACTOR.auth_time_seconds, "email_verified": False}
                    expected = "403 Forbidden"
                elif fault == "hidden":
                    db.hide()
                elif fault == "newer-source":
                    row = db.rows[db.marker]
                    db.rows[db.marker] = Document(HIDDEN, row.fields | {"updatedAt": Timestamp(HIDDEN)})
                elif fault == "missing-head":
                    del db.rows[head]
                elif fault == "missing-operation":
                    del db.rows[receipt]
                elif fault in ("wrong-operation", "wrong-design"):
                    row = db.rows[receipt]
                    change = {"action": "replace"} if fault == "wrong-operation" else {"designId": "foreign_synthetic_1"}
                    db.rows[receipt] = Document(row.version, row.fields | change)
                elif fault == "generation":
                    path = ("communityAccountErasureAccountGenerations", UID)
                    db.rows[path] = Document(AT, {"createdAtMs": ACTOR.auth_time_seconds * 1000 + 1})
                else:
                    db.rows[native_erasure_operation_path(UID)] = Document(AT, {})
                before = dict(db.rows)
                status, reply = invoke(db, sender, "finalize", body_override=body, render=renderer, **kwargs)
                self.assertEqual(status, expected)
                self.assertEqual(db.rows, before)
                self.assertEqual(db.commits, [])
                renderer.assert_not_called()
                sender.assert_not_called()
                self.assertNotIn(NONCE, repr(reply))
                self.assertNotIn(UID, repr(reply))

    def test_current_owner_recovery_refuses_new_head_committed_during_render(self):
        db = FirestoreFixture()
        sender = Mock(return_value=True)
        next_nonce = "e" * 64

        def moved(*args, **kwargs):
            stamp = Timestamp(HIDDEN)
            row = db.rows[db.marker]
            head = {"schema": 1, "operationId": next_nonce, "committedAt": stamp}
            db.rows[db.marker] = Document(HIDDEN, row.fields | {"publishedAt": stamp, "updatedAt": stamp})
            db.rows[("regularGalleryHeads", UID + "_1")] = Document(HIDDEN, head)
            db.rows[("regularGalleryOperations", next_nonce)] = Document(HIDDEN, head | {"designId": UID + "_1", "action": "publish"})
            return fixture_render(*args, **kwargs)

        status, _ = invoke(db, sender, "finalize", body_override={"incarnation": INCARNATION, "deliveryReceipt": 1},
                           render=moved)
        self.assertEqual(status, "409 Conflict")
        self.assertEqual(db.commits, [])
        self.assertFalse(any(path[0] in ("regularGalleryStableSlots", "regularGalleryFinalOperations", "regularGalleryDelivery")
                             for path in db.rows))
        sender.assert_not_called()

    def test_exact_committed_event_envelope_from_native_receipt_without_extra_writes(self):
        db = skewed_first_publish_fixture()
        sender = Mock(return_value=False)
        self.assertEqual(invoke(db, sender, "finalize")[0], "200 OK")
        key, = (path for path in db.rows if path[0] == "regularGalleryDelivery")
        stored = read_trusted_regular_stable_asset_descriptor(db, key[1], enabled=True)
        expected = sha256(json.dumps({"descriptor": stored["descriptor"], "pngSha256": stored["pngSha256"],
                                      "profileSha256": stored["profileSha256"]}, sort_keys=True,
                                     separators=(",", ":")).encode("ascii")).hexdigest()
        before = dict(db.rows)
        commits = list(db.commits)
        event = prepare_committed_regular_event(db, key[1], enabled=True)
        self.assertEqual(event.source_version, db.rows[db.marker].version)
        self.assertEqual(event.delivery_revision, 1)
        self.assertEqual(event.content_envelope(), {"schema": 1, "kind": "regular", "wake": key[1], "revision": expected})
        self.assertEqual(event.content_revision, expected)
        self.assertNotIn(UID, repr(event))
        self.assertNotIn(key[1], repr(event))
        self.assertEqual(before, db.rows)
        self.assertEqual(commits, db.commits)
        self.assertEqual(sender.call_count, 1)  # no new dispatch by event preparation
        sender.return_value = True
        self.assertEqual(invoke(db, sender, "reconcile")[1]["delivery"], "accepted")
        accepted = prepare_committed_regular_event(db, key[1], enabled=True)
        self.assertEqual(event, accepted)  # ACK does not change logical event revision

    def test_committed_event_default_off_and_current_durable_fences(self):
        for fault in ("missing-delivery", "old-delivery", "missing-receipt", "missing-profile", "hidden", "erasure"):
            with self.subTest(fault=fault):
                db = FirestoreFixture()
                sender = Mock(return_value=False)
                self.assertEqual(invoke(db, sender, "finalize")[0], "200 OK")
                key, = (path for path in db.rows if path[0] == "regularGalleryDelivery")
                with self.assertRaises(InvalidVector):
                    prepare_committed_regular_event(db, key[1])
                if fault == "missing-delivery":
                    del db.rows[key]
                elif fault == "old-delivery":
                    row = db.rows[key]
                    db.rows[key] = Document(row.version, row.fields | {"sourceVersion": CREATED})
                elif fault == "missing-receipt":
                    del db.rows[("regularGalleryOperations", NONCE)]
                elif fault == "missing-profile":
                    path, = (path for path in db.rows if path[0] == "regularGalleryCanonicalProfile")
                    del db.rows[path]
                elif fault == "hidden":
                    db.hide()
                else:
                    collection, fence = native_erasure_operation_path(UID)
                    db.rows[(collection, fence)] = Document(AT, {})
                snapshot = dict(db.rows)
                writes = list(db.commits)
                with self.assertRaises(InvalidVector):
                    prepare_committed_regular_event(db, key[1], enabled=True)
                self.assertEqual(snapshot, db.rows)
                self.assertEqual(writes, db.commits)
                self.assertEqual(sender.call_count, 1)

    def test_original_request_time_precision_skew_delivers_and_reconciles_without_new_artifact(self):
        db = skewed_first_publish_fixture()
        sender = Mock(return_value=False)
        before = db.rows[db.marker]
        self.assertEqual(invoke(db, sender, "finalize", finalize_receipt=True),
                         ("200 OK", {"status": "ready", "delivery": "pending"}))
        self.assertEqual(sender.call_count, 1)
        original = {key: row for key, row in db.rows.items() if key[0] != "regularGalleryDelivery"}
        stable_key, = (key for key in db.rows if key[0] == "regularGalleryDelivery")
        self.assertEqual(db.rows[stable_key].fields["revision"], 1)
        sender.return_value = True
        self.assertEqual(invoke(db, sender, "reconcile"),
                         ("200 OK", {"status": "reconciled", "delivery": "accepted"}))
        self.assertEqual(sender.call_count, 2)
        self.assertEqual(db.rows[stable_key].fields["revision"], 1)
        self.assertEqual(db.rows[db.marker], before)
        self.assertEqual({key: db.rows[key] for key in original}, original)
        self.assertEqual(invoke(db, sender, "reconcile")[1]["delivery"], "accepted")
        self.assertEqual(sender.call_count, 2)

    def test_skew_exception_preserves_later_revisions_and_original_authority_fences(self):
        for failure, expected_phase in (
            ("later-revision", "source-clock"), ("changed-field", "source-clock"),
            ("wrong-incarnation", "source-clock"), ("missing-receipt", "original-receipt"),
            ("wrong-binding", "original-binding"), ("missing-png", "original-png"),
            ("malformed-delivery", "durable-revision"),
        ):
            with self.subTest(failure=failure):
                db = skewed_first_publish_fixture()
                sender = Mock(return_value=False)
                self.assertEqual(invoke(db, sender, "finalize")[0], "200 OK")
                self.assertEqual(sender.call_count, 1)
                row = db.rows[db.marker]
                if failure == "later-revision":
                    db.rows[db.marker] = Document("2026-12-20T00:00:02.999123Z", row.fields)
                elif failure == "changed-field":
                    db.rows[db.marker] = Document(row.version, row.fields | {
                        "updatedAt": Timestamp("2026-12-20T00:00:01.124Z"),
                    })
                elif failure == "wrong-incarnation":
                    db.rows[db.marker] = Document(row.version, row.fields | {
                        "createdAt": Timestamp("2026-12-20T00:00:00.001Z"),
                    })
                elif failure == "missing-receipt":
                    del db.rows[("regularGalleryOperations", NONCE)]
                elif failure == "wrong-binding":
                    key, = (key for key in db.rows if key[0] == "regularGalleryStableSlots")
                    row = db.rows[key]
                    db.rows[key] = Document(row.version, row.fields | {"sourceVersion": HIDDEN})
                elif failure == "missing-png":
                    key, = (key for key in db.rows if key[0] == "regularGalleryCanonicalPng")
                    del db.rows[key]
                else:
                    key, = (key for key in db.rows if key[0] == "regularGalleryDelivery")
                    row = db.rows[key]
                    db.rows[key] = Document(row.version, row.fields | {"revision": 0})
                before = dict(db.rows)
                output = StringIO()
                with redirect_stdout(output):
                    self.assertEqual(invoke(db, sender, "reconcile"),
                                     ("409 Conflict", {"status": "not_ready"}))
                self.assertEqual(output.getvalue(), "pointify-regular-reconcile phase=" + expected_phase + "\n")
                self.assertEqual(sender.call_count, 1)
                self.assertEqual(db.rows, before)

    def test_initial_pending_is_atomic_and_same_owner_replay_acknowledges_without_poll(self):
        db = FirestoreFixture()
        sender = Mock(return_value=False)
        db.reject_writes = True
        self.assertEqual(invoke(db, sender, "finalize")[0], "503 Service Unavailable")
        sender.assert_not_called()
        self.assertEqual(db.commits, [])
        db.reject_writes = False
        self.assertEqual(invoke(db, sender, "finalize"), ("200 OK", {"status": "ready"}))
        key, = (key for key in db.commits[0] if key[0] == "regularGalleryDelivery")
        self.assertTrue(any(k[0] == "regularGalleryCanonicalPng" for k in db.commits[0]))
        self.assertEqual(db.rows[key].fields["revision"], 1)
        self.assertEqual(db.rows[key].fields["state"], "pending")

        # A fresh mount represents a lost process; Firestore pending survives and no new selector is accepted.
        wrong = {"sub": "another_owner", "auth_time": ACTOR.auth_time_seconds, "email_verified": True}
        self.assertEqual(invoke(db, sender, "reconcile", claims=wrong)[0], "409 Conflict")
        self.assertEqual(sender.call_count, 1)
        sender.return_value = True
        self.assertEqual(invoke(db, sender, "reconcile"), ("200 OK", {"status": "reconciled", "delivery": "accepted"}))
        self.assertEqual(db.rows[key].fields["state"], "accepted")
        self.assertEqual(db.rows[key].fields["revision"], 1)
        sender.assert_called_with({"kind": "regular", "stableId": key[1]})
        self.assertEqual(invoke(db, sender, "reconcile")[1]["delivery"], "accepted")
        self.assertEqual(invoke(db, sender, "reconcile", receipt=False), ("200 OK", {"status": "reconciled"}))
        self.assertEqual(sender.call_count, 2)

    def test_same_finalize_nonce_reuses_original_and_only_replays_pending_delivery(self):
        db = FirestoreFixture()
        render = Mock(side_effect=fixture_render)
        sender = Mock(return_value=False)
        self.assertEqual(invoke(db, sender, "finalize", render=render), ("200 OK", {"status": "ready"}))
        initial = dict(db.commits[0])
        sender.assert_called_once()
        render.assert_called_once()
        sender.return_value = True

        # A fresh mount using the identical committed receipt sees the original and resumes pending delivery.
        self.assertEqual(invoke(db, sender, "finalize", render=render), ("200 OK", {"status": "ready"}))
        self.assertEqual(2, len(db.commits))
        self.assertEqual(["regularGalleryDelivery"], [key[0] for key in db.commits[-1]])
        self.assertEqual(2, sender.call_count)
        render.assert_called_once()
        for key, row in initial.items():
            if key[0] != "regularGalleryDelivery":
                self.assertEqual(row, db.rows[key])

        # After acknowledgement, neither PNG nor wake nor database commit repeats.
        self.assertEqual(invoke(db, sender, "finalize", render=render), ("200 OK", {"status": "ready"}))
        self.assertEqual((1, 2, 2), (render.call_count, sender.call_count, len(db.commits)))

    def test_explicit_finalize_receipt_reports_only_wake_state(self):
        db = FirestoreFixture()
        sender = Mock(return_value=False)
        self.assertEqual(invoke(db, sender, "finalize", finalize_receipt=True),
                         ("200 OK", {"status": "ready", "delivery": "pending"}))
        sender.return_value = True
        self.assertEqual(invoke(db, sender, "finalize", finalize_receipt=True),
                         ("200 OK", {"status": "ready", "delivery": "accepted"}))
        self.assertEqual(invoke(db, sender, "finalize"), ("200 OK", {"status": "ready"}))
        self.assertEqual(sender.call_count, 2)

    def test_actual_sender_pending_then_same_receipt_replay_is_diagnostic_and_create_once(self):
        db = FirestoreFixture()
        render = Mock(side_effect=fixture_render)
        requests = []
        reject = True

        class Response:
            def __init__(self, url, status, data=None):
                self.url, self.status, self.data = url, status, data

            def geturl(self):
                return self.url

            def read(self, limit):
                return json.dumps(self.data).encode()[:limit]

            def __enter__(self):
                return self

            def __exit__(self, *_):
                return False

        def transport(request, timeout):
            requests.append(request.full_url)
            if request.full_url == INSTALL:
                return Response(INSTALL, 201, {
                    "permissions": {"actions": "write"},
                    "repositories": [{"id": REPO_ID, "full_name": REPOSITORY}],
                    "token": "ghs_fixture_never_log_this_token",
                })
            self.assertEqual(request.full_url, DISPATCH)
            if reject:
                raise HTTPError(DISPATCH, 503, "fixture private error, not logged", None, None)
            return Response(DISPATCH, 204)

        output = StringIO()
        with patch("gallery_event_app_sender.jwt.encode", return_value="fixture-private-assertion"):
            sender = make_gallery_event_sender(open_request=transport, load_key=lambda: b"fixture-key",
                                               diagnostic=_log_gallery_event_phase)
            with redirect_stdout(output):
                self.assertEqual(invoke(db, sender, "finalize", render=render, finalize_receipt=True),
                                 ("200 OK", {"status": "ready", "delivery": "pending"}))
                initial = dict(db.commits[0])
                reject = False
                self.assertEqual(invoke(db, sender, "finalize", render=render, finalize_receipt=True),
                                 ("200 OK", {"status": "ready", "delivery": "accepted"}))
                self.assertEqual(invoke(db, sender, "finalize", render=render, finalize_receipt=True),
                                 ("200 OK", {"status": "ready", "delivery": "accepted"}))
        self.assertEqual(output.getvalue().splitlines(), [
            "pointify-gallery-app-delivery phase=workflow-dispatch http=503",
            "pointify-regular-gallery-delivery phase=send-rejected",
            "pointify-regular-gallery-delivery phase=accepted",
            "pointify-regular-gallery-delivery phase=already-accepted",
        ])
        self.assertEqual(requests, [INSTALL, DISPATCH, INSTALL, DISPATCH])
        render.assert_called_once()
        self.assertEqual(2, len(db.commits))
        self.assertEqual(["regularGalleryDelivery"], [key[0] for key in db.commits[-1]])
        for key, row in initial.items():
            if key[0] != "regularGalleryDelivery":
                self.assertEqual(row, db.rows[key])

    def test_precheck_and_ack_failures_are_distinct_without_new_publication(self):
        db = FirestoreFixture()
        render = Mock(side_effect=fixture_render)
        sender = Mock(return_value=False)
        with redirect_stdout(StringIO()):
            self.assertEqual(invoke(db, sender, "finalize", render=render, finalize_receipt=True),
                             ("200 OK", {"status": "ready", "delivery": "pending"}))
        sender.reset_mock()
        initial = dict(db.commits[0])
        output = StringIO()
        with patch("regular_firestore_contract._observe_regular_delivery", side_effect=RuntimeError("private")):
            with redirect_stdout(output):
                self.assertEqual(invoke(db, sender, "finalize", render=render, finalize_receipt=True),
                                 ("200 OK", {"status": "ready", "delivery": "pending"}))
        sender.assert_not_called()
        sender.return_value = True
        db.reject_writes = True
        with redirect_stdout(output):
            self.assertEqual(invoke(db, sender, "finalize", render=render, finalize_receipt=True),
                             ("200 OK", {"status": "ready", "delivery": "pending"}))
        sender.assert_called_once()
        render.assert_called_once()
        self.assertEqual(len(db.commits), 1)
        self.assertEqual(initial, db.commits[0])
        self.assertEqual(output.getvalue().splitlines(), [
            "pointify-regular-gallery-delivery phase=precheck-unavailable",
            "pointify-regular-gallery-delivery phase=ack-unavailable",
        ])

    def test_partial_original_never_rerenders_or_replays_delivery(self):
        for collection in ("regularGalleryCanonicalPng", "regularGalleryCanonicalProfile", "regularGalleryStableSlots"):
            with self.subTest(collection=collection):
                db = FirestoreFixture()
                sender = Mock(return_value=False)
                self.assertEqual(invoke(db, sender, "finalize")[0], "200 OK")
                key, = [key for key in db.rows if key[0] == collection]
                del db.rows[key]
                sender.reset_mock()
                render = Mock(side_effect=AssertionError("must not recreate a missing original"))
                self.assertEqual(invoke(db, sender, "finalize", render=render)[0], "409 Conflict")
                self.assertEqual(len(db.commits), 1)
                render.assert_not_called()
                sender.assert_not_called()

    def test_old_acceptance_does_not_ack_new_retirement_or_erase(self):
        db = FirestoreFixture()

        def race(_event):
            db.hide()
            db.transact(lambda tx: prepare_regular_reconcile_delivery(
                db, tx, ACTOR, slot=1, incarnation_hint=INCARNATION, enabled=True,
            ))
            return True

        self.assertEqual(invoke(db, race, "finalize")[1], {"status": "ready"})
        key, = (key for key in db.rows if key[0] == "regularGalleryDelivery")
        chosen = db.rows[key].fields
        self.assertEqual((chosen["revision"], chosen["visibility"], chosen["state"]), (2, "retired", "pending"))
        self.assertNotIn("pngSha256", chosen)

        def erase(_event):
            parent, operation = native_erasure_operation_path(UID)
            db.rows[(parent, operation)] = Document(HIDDEN, {"state": "pending"})
            return True

        self.assertEqual(invoke(db, erase, "reconcile")[1]["delivery"], "pending")
        self.assertEqual(db.rows[key].fields, chosen)


if __name__ == "__main__":
    unittest.main()


class SharedCreatorPublicationTest(unittest.TestCase):
    def new_fixture(self):
        db = FirestoreFixture()
        db.rows[("profiles", UID)] = Document(AT, {"handle": "lunar_otter_1234", "displayName": "lunar_otter_1234"})
        return db

    def run_expert(self, db):
        key, job = sha256(UID.encode("ascii")).hexdigest(), "c" * 64
        png = fixture_render()
        digest = sha256(png).hexdigest()
        db.rows.update({
            ("config", "expertRecipeQueue"): Document(AT, {"enabled": True, "verifiedUsersEnabled": True}),
            ("expertV2TrustedJobs", key + "-" + job): Document(AT, {
                "status": "ready", "owner": key, "reviewSha256": digest,
            }),
            ("expertV2PrivateReviews", key + "-" + job): Document(AT, {
                "ownerUid": UID, "createdAt": Timestamp(CREATED), "payload": png, "sha256": digest,
                "mime": "image/png", "hotspotX": .5, "hotspotY": .5,
            }),
        })
        def request(action, body):
            if action == "beginTransaction":
                return {"transaction": "fixture"}
            assert body["transaction"] == "fixture"
            if action == "rollback":
                return {}
            if action == "commit":
                def write_set(_tx):
                    writes = []
                    for write in body["writes"]:
                        if "currentDocument" not in write:
                            name = write["update"]["name"]
                            path = tuple(name.split("/documents/", 1)[1].split("/", 1))
                            current = db.rows.get(path)
                            expected = {"exists": False} if current is None else {"updateTime": current.version}
                            write = write | {"currentDocument": expected}
                        writes.append(write)
                    return None, writes
                db.transact(write_set)
                return {}
            assert action == "batchGet"
            result = []
            for name in body["documents"]:
                path = tuple(name.split("/documents/", 1)[1].split("/", 1))
                value = db.rows.get(path)
                result.append({"missing": name} if value is None else
                              {"found": {"name": name, "fields": fields(value.fields)}})
            return result
        wrapper = SimpleNamespace(client=db, request=request, path=lambda name: db.path(name.split("/")))
        _publish(wrapper, UID, job, digest, lambda: datetime(2026, 12, 20, 0, 0, 2, tzinfo=timezone.utc),
                 creator_enrollment=True)

    def test_real_regular_and_expert_transactions_share_one_alias_in_either_order(self):
        for expert_first in (True, False):
            with self.subTest(expert_first=expert_first):
                db = self.new_fixture()
                if expert_first:
                    self.run_expert(db)
                self.assertEqual(("200 OK", {"status": "ready"}),
                                 invoke(db, None, "finalize", creator_enrollment=True))
                if not expert_first:
                    self.run_expert(db)
                aliases = [key for collection, key in db.rows if collection == "creatorPortfolioAliasEnrollments"]
                owners = [key for collection, key in db.rows if collection == "creatorPortfolioOwnerEnrollments"]
                self.assertEqual(1, len(aliases))
                self.assertEqual(1, len(owners))
                self.assertEqual(2, len(db.commits))
                self.assertIn(("creatorPortfolioAliasEnrollments", aliases[0]), db.commits[0])
                self.assertNotIn(("creatorPortfolioAliasEnrollments", aliases[0]), db.commits[1])
                scope = resolve_creator_enrollment(db, "fixture", aliases[0])
                self.assertEqual(UID, scope.uid)
                self.assertEqual(1740000000000, scope.generation)
                self.assertEqual(("200 OK", {"status": "ready"}),
                                 invoke(db, None, "finalize", creator_enrollment=True))
                self.assertEqual(2, len(db.commits))

    def test_erase_race_after_render_and_bad_claims_commit_nothing(self):
        db = self.new_fixture()
        _, erasure = native_erasure_operation_path(UID)

        def erasing_render(*args, **kwargs):
            db.rows[("communityAccountErasureOwnerFences", erasure.upper())] = Document(AT, {})
            return fixture_render(*args, **kwargs)

        response = invoke(db, None, "finalize", creator_enrollment=True, render=erasing_render)
        self.assertEqual("409 Conflict", response[0])
        self.assertEqual([], db.commits)
        del db.rows[("communityAccountErasureOwnerFences", erasure.upper())]
        wrong = {"sub": "wrong_user", "email_verified": True, "auth_time": ACTOR.auth_time_seconds}
        self.assertEqual("409 Conflict",
                         invoke(db, None, "finalize", claims=wrong, creator_enrollment=True)[0])
        self.assertEqual([], db.commits)

    def test_v2_public_locator_roundtrip_exact_committed_native_original(self):
        from regular_event_v2_adapter import NAME_POLICY, prepare_from_committed, receive_current
        from gallery_event_v2_contract import classify_against_current
        db = self.new_fixture()
        # Even a stored free-text title is not authority for automatic naming.
        source = db.rows[db.marker]
        db.rows[db.marker] = Document(source.version, source.fields | {"title": "Synthetic private-looking title"})
        sender = Mock(return_value=False)
        self.assertEqual(invoke(db, sender, "finalize", creator_enrollment=True)[0], "200 OK")
        stable, = [key for collection, key in db.rows if collection == "regularGalleryDelivery"]
        before = dict(db.rows)
        commits = list(db.commits)
        event = prepare_from_committed(db, stable, enabled=True)
        inputs = event.dispatch_inputs()
        self.assertEqual(set(inputs), {"event"})
        raw = inputs["event"]
        for private in (stable, UID, NONCE, db.rows[db.marker].version, "Synthetic private-looking title"):
            self.assertNotIn(private, raw)
            self.assertNotIn(private, json.dumps(event.metadata))
        self.assertEqual(json.loads(raw)["event"]["revision"], 1)
        self.assertEqual(event.png, fixture_render())
        self.assertEqual(event.metadata["creatorName"], "@lunar_otter_1234")
        self.assertEqual((event.metadata["title"], event.metadata["namePolicy"]), ("White Arrow", NAME_POLICY))
        self.assertEqual(len(event.locator.publication_id), 32)
        fresh = receive_current(db, raw, enabled=True)
        self.assertEqual(event, fresh)
        self.assertEqual(classify_against_current(event.envelope, fresh.envelope, event.envelope), "duplicate")
        self.assertEqual(db.rows, before)
        self.assertEqual(db.commits, commits)
        self.assertEqual(sender.call_count, 1)
        sender.return_value = True
        self.assertEqual(invoke(db, sender, "reconcile")[1]["delivery"], "accepted")
        self.assertEqual(event, receive_current(db, raw, enabled=True))

    def test_v2_public_locator_fails_closed_without_fresh_authority(self):
        from regular_event_v2_adapter import prepare_from_committed, receive_current, _json
        db = self.new_fixture()
        sender = Mock(return_value=False)
        self.assertEqual(invoke(db, sender, "finalize", creator_enrollment=True)[0], "200 OK")
        stable, = [key for collection, key in db.rows if collection == "regularGalleryDelivery"]
        with self.assertRaises(ValueError):
            prepare_from_committed(db, stable)
        event = prepare_from_committed(db, stable, enabled=True)
        raw = event.dispatch_inputs()["event"]
        wire = json.loads(raw)
        for altered in (
            wire | {"privateStableId": stable},
            wire | {"title": "not accepted"},
            wire | {"publicationId": "f" * 32},
            wire | {"creatorAlias": "f" * 32},
            wire | {"event": wire["event"] | {"revision": 2}},
            wire | {"event": wire["event"] | {"commitment": "f" * 64}},
            wire | {"event": wire["event"] | {"fence": "f" * 64}},
        ):
            with self.subTest(altered=altered), self.assertRaises(Exception):
                receive_current(db, _json(altered).decode("ascii"), enabled=True)
        key = ("regularGalleryDelivery", stable)
        delivery = db.rows[key]
        db.rows[key] = Document(delivery.version, delivery.fields | {"sourceVersion": CREATED})
        with self.assertRaises(Exception):
            receive_current(db, raw, enabled=True)
        db.rows[key] = delivery
        db.hide()
        with self.assertRaises(Exception):
            receive_current(db, raw, enabled=True)
        self.assertEqual(sender.call_count, 1)

    def test_generated_regular_names_are_deterministic_finite_and_profile_bound(self):
        from regular_event_v2_adapter import generated_regular_title, _json
        template = {"format": "pointify-profile", "version": 1, "name": "Community cursor", "image": None,
                    "shape": "Arrow", "fill": -1, "outline": -16777216, "size": 34, "stroke": 2,
                    "opacity": 1, "x": .2, "y": .1}

        def name(profile):
            canonical = _json(profile)
            return generated_regular_title(canonical, sha256(canonical).hexdigest())

        def argb(rgb):
            return rgb - 0x1000000

        for changes, expected in (
            ({"shape": "ClassicArrow", "fill": argb(0x222B30), "outline": argb(0x86C8AB)}, "Mint Classic Arrow"),
            ({"shape": "Diamond", "fill": argb(0xDFA84C), "outline": argb(0x593616)}, "Amber Diamond"),
            ({"shape": "Arrow", "fill": argb(0xFFF3D8), "outline": argb(0x223968)}, "Ivory Arrow"),
            ({"shape": "ModernDex", "fill": -16777216, "outline": -1}, "Black Modern DeX"),
        ):
            self.assertEqual(name(template | changes), expected)
            self.assertEqual(name(template | changes), name(template | changes))
        for changes in ({"name": "local private design"}, {"shape": "arbitrary user words"},
                        {"fill": True}, {"outline": 0}, {"image": "import"}, {"privateTitle": "never"}):
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                name(template | changes)
        with self.assertRaises(ValueError):
            generated_regular_title(_json(template), "0" * 64)

    def test_exact_runtime_finalize_dispatch_and_protected_current_read(self):
        from gallery_event_app_sender import ACTOR_ID
        from regular_event_runtime import ROUTE, _make_exact_receiver, _post_commit
        db = self.new_fixture()
        render = Mock(side_effect=fixture_render)
        requests = []
        dispatch_inputs = []

        class Response:
            def __init__(self, url, status, data=None):
                self.url, self.status, self.data = url, status, data

            def geturl(self):
                return self.url

            def read(self, limit):
                return json.dumps(self.data).encode()[:limit]

            def __enter__(self):
                return self

            def __exit__(self, *_):
                return False

        def transport(request, timeout):
            self.assertEqual(timeout, 4)
            requests.append(request.full_url)
            body = json.loads(request.data)
            if request.full_url == INSTALL:
                self.assertEqual(body, {"repository_ids": [REPO_ID], "permissions": {"actions": "write"}})
                return Response(INSTALL, 201, {"permissions": {"actions": "write"},
                                  "repositories": [{"id": REPO_ID, "full_name": REPOSITORY}],
                                  "token": "ghs_fixture_never_log_this_token"})
            self.assertEqual(request.full_url, DISPATCH)
            self.assertEqual(body["ref"], "main")
            self.assertEqual(set(body["inputs"]), {"event"})
            dispatch_inputs.append(body["inputs"]["event"])
            return Response(DISPATCH, 204)

        with patch("gallery_event_app_sender.jwt.encode", return_value="fixture-private-assertion"):
            exact = make_gallery_event_sender(open_request=transport, load_key=lambda: b"fixture-key", exact_regular=True)
            self.assertFalse(exact({"kind": "regular", "stableId": "f" * 64}))
            callback = _post_commit(db, exact)
            self.assertEqual(invoke(db, callback, "finalize", creator_enrollment=True, render=render,
                                    finalize_receipt=True), ("200 OK", {"status": "ready", "delivery": "accepted"}))
            self.assertEqual(invoke(db, callback, "finalize", creator_enrollment=True, render=render,
                                    finalize_receipt=True), ("200 OK", {"status": "ready", "delivery": "accepted"}))
        self.assertEqual(requests, [INSTALL, DISPATCH])
        render.assert_called_once()
        raw, = dispatch_inputs
        stable, = [key for collection, key in db.rows if collection == "regularGalleryDelivery"]
        self.assertNotIn(stable, raw)
        self.assertNotIn(UID, raw)
        proof_factory = Mock(return_value=db)
        before = list(db.commits)

        def request(app, *, method="POST", auth="Bearer fixture", wire=raw):
            response = []
            payload = wire.encode("ascii")
            env = {"PATH_INFO": ROUTE, "REQUEST_METHOD": method, "HTTP_AUTHORIZATION": auth,
                   "CONTENT_TYPE": "application/json", "CONTENT_LENGTH": str(len(payload)),
                   "wsgi.input": BytesIO(payload)}
            result = app(env, lambda status, _headers: response.append(status))
            return response[0], json.loads(b"".join(result))

        self.assertEqual(request(_make_exact_receiver(proof_factory, None))[0], "404 Not Found")
        app = _make_exact_receiver(proof_factory, object(), enabled=True)
        with patch("regular_event_runtime.verify_library_event_writer", return_value=False):
            self.assertEqual(request(app)[0], "403 Forbidden")
        proof_factory.assert_not_called()
        with patch("regular_event_runtime.verify_library_event_writer", return_value=True) as verify:
            self.assertEqual(request(app, method="GET")[0], "400 Bad Request")
            self.assertEqual(request(app, wire=raw + " ")[0], "400 Bad Request")
            proof_factory.assert_not_called()
            status, body = request(app)
            self.assertEqual(status, "200 OK")
            self.assertEqual(body["metadata"]["title"], "White Arrow")
            self.assertEqual(body["metadata"]["creatorName"], "@lunar_otter_1234")
            self.assertEqual(body["pngSha256"], sha256(fixture_render()).hexdigest())
            self.assertEqual(request(app), (status, body))
            self.assertNotIn(stable, json.dumps(body))
            self.assertEqual(verify.call_args.kwargs, {"trusted_app_actor_id": ACTOR_ID})
            self.assertEqual(before, db.commits)
            db.hide()
            self.assertEqual(request(app), ("503 Service Unavailable", {"status": "unavailable"}))
            self.assertFalse(callback({"kind": "regular", "stableId": stable}))
        self.assertEqual(requests, [INSTALL, DISPATCH])

    def test_authenticated_current_owner_redrive_only_once_after_verified_prewrite_failure(self):
        from regular_event_runtime import _typed_post_commit
        from regular_downstream_outcome import COLLECTION, record_verified_workflow_phase
        for accepted in (True, False):
            with self.subTest(accepted=accepted):
                db = self.new_fixture()
                exact, retirement = Mock(return_value=True), Mock(return_value=True)
                callback = _typed_post_commit(db, exact, retirement, write_db_factory=lambda _:db)
                renderer = Mock(side_effect=fixture_render)
                self.assertEqual(invoke(db, callback, "finalize", creator_enrollment=True,
                                        finalize_receipt=True, render=renderer)[1]["delivery"], "accepted")
                raw = exact.call_args.args[0].dispatch_inputs()["event"]
                original = dict(db.rows)
                source = "a" * 40
                self.assertTrue(record_verified_workflow_phase(db, raw, source, "10", "begun"))
                self.assertTrue(record_verified_workflow_phase(db, raw, source, "10", "prewrite_failed"))
                # Native automatic nonce wakes and ordinary reconciliation are not an explicit owner Retry.
                self.assertEqual(invoke(db, callback, "finalize", finalize_receipt=True, render=renderer)[1]["delivery"], "accepted")
                exact.assert_called_once()
                self.assertEqual(invoke(db, callback, "finalize", body_override={"incarnation":"1797724801:0","deliveryReceipt":1})[0], "409 Conflict")
                exact.assert_called_once()
                exact.return_value = accepted
                body = {"incarnation":INCARNATION,"deliveryReceipt":1}
                expected = "accepted" if accepted else "pending"
                self.assertEqual(invoke(db, callback, "finalize", body_override=body, render=renderer)[1]["delivery"], expected)
                self.assertEqual(exact.call_count, 2)
                self.assertEqual(exact.call_args.args[0].dispatch_inputs()["event"], raw)
                self.assertEqual(renderer.call_count, 1)
                retirement.assert_not_called()
                self.assertEqual({k:v for k,v in db.rows.items() if k[0] != COLLECTION}, original)
                self.assertEqual(invoke(db, callback, "finalize", body_override=body, render=renderer)[1]["delivery"], "accepted")
                self.assertEqual(exact.call_count, 2)
                if accepted:
                    self.assertTrue(record_verified_workflow_phase(db, raw, "b"*40, "11", "begun"))
                    self.assertTrue(record_verified_workflow_phase(db, raw, "b"*40, "11", "prewrite_failed"))
                    invoke(db, callback, "finalize", body_override=body, render=renderer)
                    self.assertEqual(exact.call_count, 2)

    def test_exact_historical_owner_claim_is_default_off_and_irrevocable(self):
        from hashlib import sha256
        from regular_event_runtime import _typed_post_commit
        from regular_downstream_outcome import (COLLECTION, HISTORICAL_RUN_ID, HISTORICAL_SOURCE,
            record_verified_workflow_phase)
        for mode in ("disabled", "wrong-pin", "proof-fails", "post-claim-fails", "success"):
            with self.subTest(mode=mode):
                db = self.new_fixture()
                exact, retirement = Mock(return_value=True), Mock(return_value=True)
                ordinary = _typed_post_commit(db, exact, retirement, write_db_factory=lambda _:db)
                renderer = Mock(side_effect=fixture_render)
                self.assertEqual(invoke(db, ordinary, "finalize", creator_enrollment=True,
                                        finalize_receipt=True, render=renderer)[1]["delivery"], "accepted")
                raw = exact.call_args.args[0].dispatch_inputs()["event"]
                original = dict(db.rows)
                digest = sha256(raw.encode("ascii")).hexdigest()
                pin = "a" * 64 if mode == "wrong-pin" else digest
                next_source = "c" * 40
                postcheck = Mock(return_value=True)
                proof = Mock(return_value=postcheck)
                if mode == "proof-fails":
                    proof.side_effect = ValueError("unproved historical absence")
                if mode == "post-claim-fails":
                    postcheck.side_effect = ValueError("uncertain after claim")
                body = {"incarnation": INCARNATION, "deliveryReceipt": 1}
                with (patch("regular_event_runtime.HISTORICAL_WIRE_SHA256", pin),
                      patch("regular_downstream_outcome.HISTORICAL_WIRE_SHA256", pin)):
                    callback = _typed_post_commit(db, exact, retirement,
                        historical_source=None if mode == "disabled" else next_source, historical_preflight=proof,
                        write_db_factory=lambda _:db)
                    # A stale incarnation never reaches the public proof or the claim.
                    self.assertEqual(invoke(db, callback, "finalize",
                        body_override={"incarnation":"1797724801:0","deliveryReceipt":1})[0], "409 Conflict")
                    proof.assert_not_called()
                    result = invoke(db, callback, "finalize", body_override=body, render=renderer)
                    rows = [v.fields for k,v in db.rows.items() if k[0] == COLLECTION]
                    self.assertEqual({k:v for k,v in db.rows.items() if k[0] != COLLECTION}, original)
                    self.assertEqual(renderer.call_count, 1)
                    retirement.assert_not_called()
                    if mode in ("disabled", "wrong-pin", "proof-fails"):
                        self.assertEqual(rows, [])
                        exact.assert_called_once()
                        self.assertEqual(proof.call_count, 1 if mode == "proof-fails" else 0)
                        postcheck.assert_not_called()
                        continue
                    self.assertEqual(len(rows), 1)
                    self.assertEqual((rows[0]["phase"], rows[0]["firstRunId"], rows[0]["firstSource"],
                                      rows[0]["historicalNextSource"]),
                                     ("redrive_claimed", HISTORICAL_RUN_ID, HISTORICAL_SOURCE, next_source))
                    proof.assert_called_once()
                    postcheck.assert_called_once()
                    self.assertEqual(result[1]["delivery"], "accepted" if mode == "success" else "pending")
                    self.assertEqual(exact.call_count, 2 if mode == "success" else 1)
                    if mode == "success":
                        newer = str(int(HISTORICAL_RUN_ID) + 1)
                        with self.assertRaises(ValueError):
                            record_verified_workflow_phase(db, raw, HISTORICAL_SOURCE, newer, "begun")
                        with self.assertRaises(ValueError):
                            record_verified_workflow_phase(db, raw, next_source, HISTORICAL_RUN_ID, "begun")
                        self.assertTrue(record_verified_workflow_phase(db, raw, next_source, newer, "begun"))
                        self.assertTrue(record_verified_workflow_phase(db, raw, next_source, newer, "prewrite_failed"))
                    # No row reset or second outbound attempt on repeat (even ambiguous).
                    invoke(db, callback, "finalize", body_override=body, render=renderer)
                    self.assertEqual(exact.call_count, 2 if mode == "success" else 1)

    def test_separate_exact_run7_triangle_owner_redrive_preserves_source_and_consumes_once(self):
        from hashlib import sha256
        from regular_event_runtime import _typed_post_commit
        import regular_downstream_outcome as outcome
        for mode in ("disabled", "wrong-source", "wrong-target", "proof-fails", "post-claim-fails", "success"):
            with self.subTest(mode=mode):
                db = self.new_fixture()
                exact, retirement = Mock(return_value=True), Mock(return_value=True)
                writer = lambda _: db
                ordinary = _typed_post_commit(db, exact, retirement, write_db_factory=writer)
                renderer = Mock(side_effect=fixture_render)
                self.assertEqual(invoke(db, ordinary, "finalize", creator_enrollment=True,
                                        finalize_receipt=True, render=renderer)[1]["delivery"], "accepted")
                event = exact.call_args.args[0]
                raw = event.dispatch_inputs()["event"]
                original = dict(db.rows)
                source = None if mode == "disabled" else ("a"*40 if mode == "wrong-source" else outcome.TRIANGLE_SOURCE)
                postcheck = Mock(return_value=True)
                proof = Mock(return_value=postcheck)
                if mode == "proof-fails": proof.side_effect = ValueError("unverified exact old run")
                if mode == "post-claim-fails": postcheck.side_effect = ValueError("ambiguous post-claim source")
                body = {"incarnation": INCARNATION, "deliveryReceipt": 1}
                with (patch.object(outcome,"TRIANGLE_STEM", "cursor-"+"f"*64 if mode == "wrong-target" else event.metadata["stem"]),
                      patch.object(outcome,"TRIANGLE_ALIAS", event.metadata["creatorAlias"]),
                      patch.object(outcome,"TRIANGLE_PNG",sha256(event.png).hexdigest()),
                      patch.object(outcome,"TRIANGLE_PROFILE",sha256(event.profile).hexdigest())):
                    with self.assertRaises(ValueError):
                        outcome.verify_review_mutation_grant(db,raw,outcome.TRIANGLE_SOURCE,outcome.TRIANGLE_RUN_ID)
                    callback = _typed_post_commit(db, exact, retirement, write_db_factory=writer,
                        triangle_source=source, triangle_preflight=proof)
                    self.assertEqual(invoke(db,callback,"finalize",body_override={"incarnation":"1797724801:0","deliveryReceipt":1})[0],"409 Conflict")
                    proof.assert_not_called()
                    result = invoke(db, callback, "finalize", body_override=body, render=renderer)
                    rows = [v.fields for k,v in db.rows.items() if k[0] == outcome.COLLECTION]
                    self.assertEqual({k:v for k,v in db.rows.items() if k[0] != outcome.COLLECTION}, original)
                    self.assertEqual(renderer.call_count,1);retirement.assert_not_called()
                    if mode not in ("post-claim-fails","success"):
                        self.assertEqual(rows,[]);exact.assert_called_once()
                        self.assertEqual(proof.call_count,1 if mode == "proof-fails" else 0)
                        continue
                    self.assertEqual(len(rows),1)
                    self.assertEqual((rows[0]["phase"],rows[0]["firstRunId"],rows[0]["triangleNextSource"]),
                                     ("redrive_claimed",outcome.TRIANGLE_RUN_ID,outcome.TRIANGLE_SOURCE))
                    self.assertNotIn("historicalNextSource",rows[0]);proof.assert_called_once();postcheck.assert_called_once()
                    self.assertEqual(exact.call_count,2 if mode == "success" else 1)
                    self.assertEqual(result[1]["delivery"],"accepted" if mode == "success" else "pending")
                    if mode == "success":
                        newer = str(int(outcome.TRIANGLE_RUN_ID)+1)
                        with self.assertRaises(ValueError):
                            outcome.record_verified_workflow_phase(db,raw,"b"*40,newer,"begun")
                        self.assertTrue(outcome.record_verified_workflow_phase(db,raw,outcome.TRIANGLE_SOURCE,newer,"begun"))
                        self.assertTrue(outcome.record_verified_workflow_phase(db,raw,outcome.TRIANGLE_SOURCE,newer,"mutation_started"))
                        self.assertTrue(outcome.verify_review_mutation_grant(db,raw,outcome.TRIANGLE_SOURCE,newer))
                    invoke(db,callback,"finalize",body_override=body,render=renderer)
                    self.assertEqual(exact.call_count,2 if mode == "success" else 1)

    def test_review_mutation_grant_checks_current_exact_phase_without_blocking_legacy(self):
        from hashlib import sha256
        from regular_event_runtime import _typed_post_commit
        from regular_downstream_outcome import (COLLECTION, record_verified_workflow_phase,
            verify_review_mutation_grant)
        db = self.new_fixture()
        exact = Mock(return_value=True)
        callback = _typed_post_commit(db, exact, Mock(return_value=True))
        self.assertEqual(invoke(db, callback, "finalize", creator_enrollment=True,
                                finalize_receipt=True)[1]["delivery"], "accepted")
        raw = exact.call_args.args[0].dispatch_inputs()["event"]
        before = dict(db.rows)
        source = "a"*40
        digest = sha256(raw.encode("ascii")).hexdigest()
        # Complete absence permits only ordinary unphased legacy review.
        self.assertTrue(verify_review_mutation_grant(db, raw, source, "10"))
        with patch("regular_downstream_outcome.HISTORICAL_WIRE_SHA256", digest):
            with self.assertRaises(ValueError):
                verify_review_mutation_grant(db, raw, source, "10")
        self.assertTrue(record_verified_workflow_phase(db, raw, source, "10", "begun"))
        with self.assertRaises(ValueError):
            verify_review_mutation_grant(db, raw, source, "10")
        self.assertTrue(record_verified_workflow_phase(db, raw, source, "10", "mutation_started"))
        self.assertTrue(verify_review_mutation_grant(db, raw, source, "10"))
        for wrong_source, wrong_run in (("b"*40,"10"),(source,"11")):
            with self.assertRaises(ValueError):
                verify_review_mutation_grant(db, raw, wrong_source, wrong_run)
        self.assertEqual({k:v for k,v in db.rows.items() if k[0] != COLLECTION}, before)

    def test_typed_native_current_and_positively_retired_are_disjoint(self):
        from regular_event_runtime import _typed_post_commit
        from regular_firestore_contract import attempt_regular_delivery
        db = self.new_fixture()
        exact, retirement = Mock(return_value=True), Mock(return_value=True)
        callback = _typed_post_commit(db, exact, retirement)
        self.assertEqual(invoke(db, callback, "finalize", creator_enrollment=True, finalize_receipt=True),
                         ("200 OK", {"status":"ready", "delivery":"accepted"}))
        key, = [key for key in db.rows if key[0] == "regularGalleryDelivery"]
        stable = key[1]
        exact.assert_called_once()
        event = exact.call_args.args[0]
        self.assertEqual(event.metadata["title"], "White Arrow")
        self.assertNotIn(stable, str(event.envelope.wire()))
        retirement.assert_not_called()
        self.assertEqual(attempt_regular_delivery(db, stable, callback), "accepted")
        exact.assert_called_once()
        db.hide()
        self.assertEqual(invoke(db, callback, "reconcile")[1]["delivery"], "accepted")
        retirement.assert_called_once_with({"kind":"regular", "stableId":stable})
        exact.assert_called_once()
        self.assertEqual((db.rows[key].fields["visibility"], db.rows[key].fields["revision"],
                          db.rows[key].fields["state"]), ("retired", 2, "accepted"))
        self.assertFalse(callback({"kind":"regular", "stableId":stable}))

    def test_typed_current_stale_choice_never_falls_back_to_retirement(self):
        from regular_event_runtime import _typed_post_commit
        from regular_event_v2_adapter import prepare_from_committed
        from regular_firestore_contract import attempt_regular_delivery, CommittedRegularChoice
        db = self.new_fixture()
        self.assertEqual(invoke(db, Mock(return_value=False), "finalize", creator_enrollment=True)[0], "200 OK")
        key, = [key for key in db.rows if key[0] == "regularGalleryDelivery"]
        stable = key[1]
        old = CommittedRegularChoice.from_pending(db.rows[key], stable)
        exact, retirement = Mock(return_value=True), Mock(return_value=True)
        callback = _typed_post_commit(db, exact, retirement)
        def race(*args, **kwargs):
            db.hide()
            db.transact(lambda tx: prepare_regular_reconcile_delivery(
                db, tx, ACTOR, slot=1, incarnation_hint=INCARNATION, enabled=True))
            return prepare_from_committed(*args, **kwargs)
        with patch("regular_event_runtime.prepare_from_committed", side_effect=race):
            self.assertEqual(attempt_regular_delivery(db, stable, callback), "pending")
        exact.assert_not_called()
        retirement.assert_not_called()
        self.assertFalse(callback(old))
        self.assertEqual((db.rows[key].fields["visibility"], db.rows[key].fields["state"]), ("retired", "pending"))
        # Only a new positively verified retired attempt uses the original wake.
        self.assertEqual(attempt_regular_delivery(db, stable, callback), "accepted")
        retirement.assert_called_once_with({"kind":"regular", "stableId":stable})

    def test_typed_revision_mismatch_and_erasure_fail_without_any_sink(self):
        from dataclasses import replace
        from regular_event_runtime import _typed_post_commit
        from regular_firestore_contract import attempt_regular_delivery, CommittedRegularChoice
        db = self.new_fixture()
        self.assertEqual(invoke(db, Mock(return_value=False), "finalize", creator_enrollment=True)[0], "200 OK")
        key, = [key for key in db.rows if key[0] == "regularGalleryDelivery"]
        stable = key[1]
        choice = CommittedRegularChoice.from_pending(db.rows[key], stable)
        exact, retirement = Mock(return_value=False), Mock(return_value=True)
        callback = _typed_post_commit(db, exact, retirement)
        self.assertFalse(callback(replace(choice, revision=choice.revision+1)))
        self.assertFalse(callback(replace(choice, visibility="retired")))
        exact.assert_not_called(); retirement.assert_not_called()
        # Real current transport rejection remains pending; no retirement fallback.
        self.assertEqual(attempt_regular_delivery(db, stable, callback), "pending")
        exact.assert_called_once(); retirement.assert_not_called()
        db.hide()
        db.transact(lambda tx: prepare_regular_reconcile_delivery(
            db, tx, ACTOR, slot=1, incarnation_hint=INCARNATION, enabled=True))
        retired = CommittedRegularChoice.from_pending(db.rows[key], stable)
        parent, operation = native_erasure_operation_path(UID)
        db.rows[(parent, operation)] = Document(HIDDEN, {"state":"pending"})
        self.assertFalse(callback(retired))
        retirement.assert_not_called()
        self.assertEqual(db.rows[key].fields["state"], "pending")

    def test_typed_sender_has_separate_default_off_gate(self):
        from gallery_event_app_sender import FLAG as APP_FLAG, SCOPE
        from regular_event_runtime import FLAG, TYPED_SENDER_FLAG, configured_typed_regular_sender
        base = SCOPE | {FLAG:"1", APP_FLAG:"1", "GOOGLE_CLOUD_PROJECT":"pointify-community-preview",
                        "POINTIFY_RENDER_GALLERY_LIBRARY_OIDC_V1":"1", "POINTIFY_RENDER_GALLERY_EVENT_LIBRARY_OIDC_V1":"1"}
        retirement = Mock(return_value=True)
        with patch("regular_event_runtime.make_gallery_event_sender") as exact:
            self.assertIsNone(configured_typed_regular_sender(self.new_fixture(), retirement, base, preview_enabled=True))
            self.assertIsNone(configured_typed_regular_sender(self.new_fixture(), retirement, base | {
                TYPED_SENDER_FLAG:"1", "POINTIFY_RENDER_GALLERY_EVENT_LIBRARY_OIDC_V1":"0"}, preview_enabled=True))
            exact.assert_not_called()
            typed = configured_typed_regular_sender(self.new_fixture(), retirement, base | {
                TYPED_SENDER_FLAG:"1"}, preview_enabled=True)
            self.assertTrue(callable(typed))
            exact.assert_called_once_with(exact_regular=True)
            retirement.assert_not_called()
