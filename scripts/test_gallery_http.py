import email.message
import io
import pathlib
import tempfile
import unittest
import urllib.error
from unittest.mock import patch
import publish_readme_gallery as publisher

class GalleryHttpFailureTest(unittest.TestCase):
    def test_provider_failure_keeps_readme_and_does_not_leak_response(self):
        for status, routing, expected in [(502, "no-deploy", "HTTP 502) (Render: no-deploy)"),
                                          (403, "private-header", "HTTP 403)")]:
            with self.subTest(status=status), tempfile.TemporaryDirectory() as base:
                readme = pathlib.Path(base, "README.md")
                readme.write_bytes(b"preserve the existing gallery")
                h = email.message.Message()
                h["x-render-routing"] = routing
                error = urllib.error.HTTPError("https://fixture.invalid/private", status, "private-reason", h, io.BytesIO(b"private-body"))
                with patch.object(publisher.Path, "read_text", side_effect=AssertionError("read attempted")), \
                     patch("urllib.request.OpenerDirector.open", side_effect=error), \
                     self.assertRaises(SystemExit) as raised:
                    publisher.main()
                self.assertIn(expected, str(raised.exception))
                self.assertNotIn("private", str(raised.exception))
                self.assertEqual(readme.read_bytes(), b"preserve the existing gallery")

    def test_network_failure_does_not_leak_url_or_raw_reason(self):
        with patch("urllib.request.OpenerDirector.open", side_effect=urllib.error.URLError("private-network-reason")), self.assertRaises(SystemExit) as raised:
            publisher.main()
        self.assertIn("(network)", str(raised.exception))
        self.assertNotIn("private", str(raised.exception))

