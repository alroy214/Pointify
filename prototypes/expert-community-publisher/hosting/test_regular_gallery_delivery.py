"""Synthetic real Regular mount + transactional pending revision replay; no network."""
from io import BytesIO
import json
import unittest
from unittest.mock import Mock

from PIL import Image

from firestore_server import Document, Firestore, Timestamp, decode_fields, native_erasure_operation_path
from preview_mount import BASE, PROJECT
from regular_firestore_contract import VerifiedRegularOwner, prepare_regular_reconcile_delivery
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

    def read(self, tx, *paths, require_complete):
        assert tx == "fixture" and require_complete
        return [self.rows.get(key) for key in paths]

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


def invoke(db, dispatch, action, *, claims=None, receipt=True):
    default = {"sub": UID, "auth_time": ACTOR.auth_time_seconds, "email_verified": True}
    app = make_regular_wsgi(db, lambda _: claims or default, fixture_render, post_commit_dispatch=dispatch)
    data = {"candidateNonce": NONCE} if action == "finalize" else {"incarnation": INCARNATION}
    if action == "reconcile" and receipt:
        data["deliveryReceipt"] = 1
    raw = json.dumps(data).encode()
    status = []
    body = b"".join(app({
        "PATH_INFO": BASE + "regular/slots/1/" + action, "REQUEST_METHOD": "POST",
        "CONTENT_TYPE": "application/json", "CONTENT_LENGTH": str(len(raw)),
        "HTTP_AUTHORIZATION": "Bearer fixture-id", "wsgi.input": BytesIO(raw),
    }, lambda value, _headers: status.append(value)))
    return status[0], json.loads(body)


class DurableRegularDeliveryTest(unittest.TestCase):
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
