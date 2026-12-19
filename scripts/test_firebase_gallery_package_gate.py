import unittest
from types import SimpleNamespace
from unittest.mock import patch

from firebase_gallery_catalog import Unavailable
from firebase_gallery_sources import PREFIX, prove_selected_profile
from firestore_server import Timestamp

TIME = "2026-12-18T00:00:00Z"
BINDING = {"kind": "vector", "sourceId": "test_1", "publishedAt": TIME}


class Fake:
    prefix = PREFIX

    def read(self, tx, path, mask):
        assert tx == "same-tx" and path == ("designs", "test_1")
        assert "payload" not in mask
        return [SimpleNamespace(fields={"ownerUid": "test", "publishedAt": Timestamp(TIME)})]


class PackageGateTest(unittest.TestCase):
    def test_invisible_binding_never_reads_or_packages(self):
        fake = Fake()
        with patch("firebase_gallery_sources._visible", return_value=False), patch.object(fake, "read") as read:
            with self.assertRaises(Unavailable):
                prove_selected_profile(fake, "same-tx", BINDING)
            read.assert_not_called()

    def test_packaging_result_is_not_returned(self):
        with patch("firebase_gallery_sources._visible", return_value=True), patch(
            "firebase_gallery_artifacts.profile_artifact", return_value=b"synthetic"
        ) as package:
            self.assertIsNone(prove_selected_profile(Fake(), "same-tx", BINDING))
            package.assert_called_once()
