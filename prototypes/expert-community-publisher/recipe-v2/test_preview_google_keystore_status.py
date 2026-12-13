from email.utils import formatdate
import io
import ssl
import unittest
from unittest.mock import patch

import preview_google_keystore_status as module

NOW = 1_800_000_000
VALID = b'{"entries":{"123":{"status":"REVOKED"},"ab0":{"status":"SUSPENDED","reason":"SOFTWARE_FLAW"}}}'


class Response(io.BytesIO):
    status = 200

    def __init__(self, raw=VALID, headers=None):
        super().__init__(raw)
        self.headers = [("Date", formatdate(NOW, usegmt=True)), ("Cache-Control", "public, max-age=600"),
                        ("Content-Type", "application/json; charset=UTF-8")] if headers is None else headers

    def getheaders(self):
        return self.headers


class GoogleStatusFixture(unittest.TestCase):
    def test_fixed_transport_and_offline_default(self):
        with patch.object(module.http.client, "HTTPSConnection") as factory, patch.object(module, "time", return_value=NOW):
            disabled = module.GoogleKeystoreStatusCache()
            self.assertFalse(disabled.refresh())
            self.assertIsNone(disabled())
            factory.assert_not_called()
            conn = factory.return_value
            conn.getresponse.return_value = Response()
            enabled = module.GoogleKeystoreStatusCache(enabled=True)
            self.assertIsNone(enabled())
            self.assertTrue(enabled.refresh())
            self.assertEqual(enabled().revoked_or_suspended_serials, {"123", "ab0"})
            self.assertFalse(enabled.refresh())
            factory.assert_called_once()
            host, port = factory.call_args.args
            context = factory.call_args.kwargs["context"]
            self.assertEqual((host, port), ("android.googleapis.com", 443))
            self.assertTrue(context.check_hostname)
            self.assertEqual((context.verify_mode, context.minimum_version),
                             (ssl.CERT_REQUIRED, ssl.TLSVersion.TLSv1_2))
            conn.request.assert_called_once_with("GET", "/attestation/status", headers={
                "Accept":"application/json", "Accept-Encoding":"identity"})
            conn.close.assert_called_once()

    def test_refuses_redirect_and_drops_previous_value_on_refresh_failure(self):
        with patch.object(module.http.client, "HTTPSConnection") as factory, patch.object(module, "time", return_value=NOW), \
                patch.object(module, "monotonic", return_value=100) as steady:
            cache = module.GoogleKeystoreStatusCache(enabled=True)
            conn = factory.return_value
            conn.getresponse.return_value = Response()
            self.assertTrue(cache.refresh())
            self.assertIsNotNone(cache())
            steady.return_value = 131
            redirect = Response(headers=[("Location", "https://example.test/not-used")])
            redirect.status = 302
            conn.getresponse.return_value = redirect
            self.assertFalse(cache.refresh())
            self.assertIsNone(cache())
            self.assertEqual(factory.call_count, 2)
            self.assertEqual(conn.request.call_count, 2)

    def test_age_and_cache_lifetime_are_independent_bounds(self):
        with patch.object(module.http.client, "HTTPSConnection") as factory, patch.object(module, "time", return_value=NOW), \
                patch.object(module, "monotonic", return_value=100) as steady:
            cache = module.GoogleKeystoreStatusCache(enabled=True)
            response = Response()
            response.headers.append(("Age", "120"))
            factory.return_value.getresponse.return_value = response
            self.assertTrue(cache.refresh())
            self.assertEqual(cache().fetched_epoch, NOW - 120)
            steady.return_value = 579
            self.assertIsNotNone(cache())
            steady.return_value = 580
            self.assertIsNone(cache())

    def test_rejects_schema_framing_and_content_failures(self):
        for invalid in (
            b'{"entries":{}}', b'{"entries":{"01":{"status":"REVOKED"}}}',
            b'{"entries":{"ab":{"status":"VALID"}}}',
            b'{"entries":{"ab":{"status":"REVOKED","status":"SUSPENDED"}}}',
            b'{"entries":{"ab":{"status":"REVOKED","expires":"2026-02-31"}}}',
            b'{"entries":{"ab":{"status":"REVOKED"}},"substitution":true}',
        ):
            with self.assertRaises(ValueError):
                module._parse(invalid)
        for field in (("Age","600"), ("Content-Length","20000000"), ("Content-Length","99"),
                      ("Cache-Control","no-store,max-age=5"), ("Content-Encoding","gzip"),
                      ("Date",formatdate(NOW+400,usegmt=True))):
            with self.subTest(field=field), patch.object(module.http.client, "HTTPSConnection") as factory, \
                    patch.object(module, "time", return_value=NOW):
                response = Response()
                response.headers = [h for h in response.headers if h[0].lower() != field[0].lower()]
                response.headers.append(field)
                factory.return_value.getresponse.return_value = response
                cache = module.GoogleKeystoreStatusCache(enabled=True)
                self.assertFalse(cache.refresh())
                self.assertIsNone(cache())

    def test_stream_limit_and_read_elapsed_allowance(self):
        with patch.object(module.http.client, "HTTPSConnection") as factory, patch.object(module, "time", return_value=NOW):
            with patch.object(module, "_MAX_BYTES", 32):
                factory.return_value.getresponse.return_value = Response()
                self.assertFalse(module.GoogleKeystoreStatusCache(enabled=True).refresh())
            steady = iter((100, 100, 111, 111))
            with patch.object(module, "monotonic", side_effect=lambda:next(steady)):
                factory.return_value.getresponse.return_value = Response()
                self.assertFalse(module.GoogleKeystoreStatusCache(enabled=True).refresh())


if __name__ == "__main__":
    unittest.main()
