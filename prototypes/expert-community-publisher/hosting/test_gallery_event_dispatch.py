"""Offline contract checks for the fixed server-side Render dispatch."""
import json
import unittest
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent / "render"))
from gallery_event_dispatch import URL, make_gallery_wake


class GalleryDispatchTests(unittest.TestCase):
    def test_only_valid_opaque_id_is_sent_to_fixed_workflow(self):
        requests = []

        class Response:
            status = 204

            def __enter__(self):
                return self

            def __exit__(self, *unused):
                return False

        def capture(request, *, timeout):
            requests.append((request, timeout))
            return Response()

        wake = make_gallery_wake("test_token_" * 3, open_request=capture)
        wake("wrong", early=False)
        operation = "a" * 64
        wake(operation, early=False)
        self.assertEqual(len(requests), 1)
        request, timeout = requests[0]
        self.assertEqual((request.full_url, request.get_method(), timeout), (URL, "POST", 4))
        self.assertEqual(json.loads(request.data), {
            "ref": "main", "inputs": {"gallery_operation": operation},
        })


if __name__ == "__main__":
    unittest.main()
