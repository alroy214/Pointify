"""Synthetic composition and fixed destination checks without external network or credentials."""
from contextlib import nullcontext
from io import BytesIO
import json
import os
import re
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

from firestore_server import Firestore
from preview_mount import BASE, PROJECT, make_client_wsgi
from regular_gallery_dispatch import WORKFLOW, make_regular_gallery_dispatch
from render_wsgi import create_app

STABLE = "b" * 64
TOKEN = "fixture_" + "x" * 32


class RegularGalleryDispatchTest(unittest.TestCase):
    def test_only_strict_opaque_payload_reaches_exact_reviewed_receiver(self):
        credential = Mock(return_value=TOKEN)
        sender = Mock(return_value=nullcontext(SimpleNamespace(status=200)))
        dispatch = make_regular_gallery_dispatch(credential, open_request=sender)
        for event in ({}, {"kind": "expert", "stableId": STABLE},
                      {"kind": "regular", "stableId": "../"}, {"kind": "regular", "stableId": STABLE, "uid": "private"}):
            self.assertFalse(dispatch(event))
        credential.assert_not_called()
        sender.assert_not_called()
        self.assertTrue(dispatch({"kind": "regular", "stableId": STABLE}))
        (request,), options = sender.call_args
        self.assertEqual({"timeout": 4}, options)
        self.assertEqual(WORKFLOW, request.full_url)
        self.assertEqual("POST", request.get_method())
        self.assertEqual({"ref": "main", "inputs": {"gallery_kind": "regular",
                                                    "gallery_operation": STABLE}}, json.loads(request.data))
        self.assertEqual("Bearer " + TOKEN, request.get_header("Authorization"))
        sender.return_value = nullcontext(SimpleNamespace(status=422))
        self.assertFalse(dispatch({"kind": "regular", "stableId": STABLE}))
        sender.side_effect = TimeoutError()
        self.assertFalse(dispatch({"kind": "regular", "stableId": STABLE}))
        self.assertEqual(3, sender.call_count)
        credential.return_value = None
        self.assertFalse(dispatch({"kind": "regular", "stableId": STABLE}))
        self.assertEqual(3, sender.call_count)

    def test_stock_gunicorn_start_never_injects_sender_and_existing_expert_request_is_unchanged(self):
        adc = Mock(side_effect=AssertionError("no network or credential use in test"))
        response = []

        def existing_expert(env, start):
            self.assertEqual(BASE + "slots/1/dispatch", env["PATH_INFO"])
            self.assertEqual("Bearer fixture-owner", env["HTTP_AUTHORIZATION"])
            start("200 OK", [("Content-Type", "application/json")])
            return [b'{"status":"existing-expert"}']

        with (patch.dict(os.environ, {"POINTIFY_WORKER_ENABLED": "0"}),
              patch("render_wsgi.enabled", return_value=True),
              patch("render_wsgi.staged_worker", return_value=lambda *_: []),
              patch("preview_mount.adc_supplier", return_value=adc),
              patch("preview_mount.make_client_wsgi", return_value=existing_expert) as make_client,
              patch("regular_gallery_dispatch.make_regular_gallery_dispatch") as sender_factory):
            app = create_app()
            make_client.assert_not_called()
            output = b"".join(app({
                "PATH_INFO": "/api/expert/v2/slots/1/dispatch", "REQUEST_METHOD": "POST",
                "CONTENT_LENGTH": "0", "HTTP_AUTHORIZATION": "Bearer fixture-owner", "wsgi.input": BytesIO(),
            }, lambda status, _headers: response.append(status)))
            self.assertEqual([("200 OK", {"status": "existing-expert"})], list(zip(response, [json.loads(output)])))
            make_client.assert_called_once_with(adc, "backup", worker=None)
            sender_factory.assert_not_called()
            adc.assert_not_called()

    def test_mounted_callback_requires_commit_and_current_authority_before_wake(self):
        markers = []
        reply = []
        event = {"kind": "regular", "stableId": STABLE}
        token = Mock(return_value=TOKEN)
        sender = Mock(return_value=nullcontext(SimpleNamespace(status=204)))
        send = make_regular_gallery_dispatch(token, open_request=sender)
        class Fixture:
            prefix = f"projects/{PROJECT}/databases/(default)/documents"
            path = Firestore.path
            failed = False
            def transact(self, callback, *, read_only=False):
                value, writes = callback("fixture")
                if not read_only:
                    if self.failed:
                        raise RuntimeError("synthetic failed commit")
                    markers.append("committed")
                return value
        db = Fixture()
        modules = {
            "pointify_recipe_worker": SimpleNamespace(PreviewFirestore=lambda *_: object(), create_wsgi=None),
            "protected_primary": SimpleNamespace(preview_primary_bridge=None),
            "publication_gateway": SimpleNamespace(make_publication_wsgi=lambda *_: lambda *args: []),
            "trusted_dispatch": SimpleNamespace(DISPATCH=re.compile("unused"), make_dispatch_wsgi=None),
        }

        def delivery(_db, stable, dispatch):
            self.assertEqual("committed", markers[-1])
            markers.append("attested")
            return "accepted" if dispatch({"kind": "regular", "stableId": stable}) else "pending"

        def invoke(app):
            data = json.dumps({"incarnation": "1797724800:1", "deliveryReceipt": 1}).encode()
            result = b"".join(app({
                "PATH_INFO": BASE + "regular/slots/1/reconcile", "REQUEST_METHOD": "POST",
                "CONTENT_LENGTH": str(len(data)), "CONTENT_TYPE": "application/json",
                "HTTP_AUTHORIZATION": "Bearer synthetic-id", "wsgi.input": BytesIO(data),
            }, lambda status, _headers: reply.append(status)))
            return reply[-1], json.loads(result) if result else {}

        selector_write = {"update": {"name": db.path(("regularGalleryStableVisibility", STABLE))}}
        with (patch.dict("sys.modules", modules),
              patch.dict(os.environ, {"POINTIFY_V2_PUBLICATION_API": "1", "GOOGLE_CLOUD_PROJECT": PROJECT,
                                      "POINTIFY_REGULAR_FINALIZE_ENABLED": "1", "FIRESTORE_EMULATOR_HOST": "",
                                      "FIREBASE_AUTH_EMULATOR_HOST": ""}),
              patch("firestore_server.Firestore", return_value=db),
              patch("preview_mount.preview_claims",
                    return_value={"sub": "synthetic_owner", "auth_time": 1760000000, "email_verified": True}),
              patch("regular_publication_mount.staged_renderer", return_value=object()),
              patch("regular_publication_mount.prepare_regular_reconcile_delivery",
                    return_value=(STABLE, [selector_write])) as prepare,
              patch("regular_publication_mount.attempt_regular_delivery", side_effect=delivery) as check,
              patch("regular_gallery_dispatch.make_regular_gallery_dispatch", return_value=send) as make):
            self.assertEqual("404 Not Found", invoke(make_client_wsgi(None, "primary",
                                                                     regular_gallery_credential=token))[0])
            make.assert_not_called()
            app = make_client_wsgi(None, "backup", regular_gallery_credential=token)
            make.assert_called_once_with(token)
            token.assert_not_called()
            db.failed = True
            self.assertEqual("503 Service Unavailable", invoke(app)[0])
            token.assert_not_called()
            check.assert_not_called()
            db.failed = False
            self.assertEqual(("200 OK", {"status": "reconciled", "delivery": "accepted"}), invoke(app))
            self.assertEqual(["committed", "attested"], markers)
            self.assertEqual(event["stableId"], json.loads(sender.call_args.args[0].data)["inputs"]["gallery_operation"])
            prepare.return_value = (STABLE, [])
            sender.side_effect = TimeoutError()
            self.assertEqual(("200 OK", {"status": "reconciled", "delivery": "pending"}), invoke(app))
            self.assertEqual(2, sender.call_count)


if __name__ == "__main__":
    unittest.main()
