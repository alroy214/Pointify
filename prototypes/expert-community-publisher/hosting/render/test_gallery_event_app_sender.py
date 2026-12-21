"""Offline mock of the provider token and nonmutating wake request."""
import json
from unittest import TestCase
from unittest.mock import Mock, patch

import gallery_event_app_sender as app


class GalleryEventSenderTest(TestCase):
    def test_exact_repository_token_and_opaque_wake(self):
        event = {"kind": "regular", "stableId": "a" * 64}
        record = {"token": "github_fixture_token_123", "permissions": {"actions": "write", "metadata": "read"},
                  "repositories": [{"id": app.REPO_ID, "full_name": app.REPOSITORY}]}

        def response(url, status, body=b""):
            row = Mock()
            row.status = status
            row.geturl.return_value = url
            row.read.return_value = body
            wrapper = Mock()
            wrapper.__enter__ = Mock(return_value=row)
            wrapper.__exit__ = Mock(return_value=False)
            return wrapper

        for valid in (True, False):
            with self.subTest(valid=valid):
                current = record if valid else record | {"permissions": {"contents": "write"}}
                transport = Mock(side_effect=[response(app.INSTALL, 201, json.dumps(current).encode()),
                                              response(app.DISPATCH, 204)])
                sender = app.make_gallery_event_sender(open_request=transport, load_key=lambda: b"fixture", clock=lambda: 1234)
                with patch.object(app.jwt, "encode", return_value="synthetic-app-jwt") as sign:
                    self.assertIs(sender(event), valid)
                    self.assertEqual(app.APP_ID, sign.call_args.args[0]["iss"])
                self.assertEqual(2 if valid else 1, transport.call_count)
                mint = transport.call_args_list[0].args[0]
                self.assertEqual({"repository_ids": [app.REPO_ID], "permissions": {"actions": "write"}},
                                 json.loads(mint.data))
                if valid:
                    wake = transport.call_args_list[1].args[0]
                    self.assertEqual(app.DISPATCH, wake.full_url)
                    self.assertEqual({"ref": "main", "inputs": {"wake": "a" * 64}}, json.loads(wake.data))

    def test_no_configured_runtime_with_wrong_service_or_missing_flag(self):
        self.assertIsNone(app.configured_gallery_event_sender(app.SCOPE, preview_enabled=True))
        self.assertIsNone(app.configured_gallery_event_sender(
            app.SCOPE | {app.FLAG: "1", "RENDER_SERVICE_ID": "other"}, preview_enabled=True))
        self.assertTrue(callable(app.configured_gallery_event_sender(
            app.SCOPE | {app.FLAG: "1"}, preview_enabled=True)))
