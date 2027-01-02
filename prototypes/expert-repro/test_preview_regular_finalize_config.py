from importlib.util import module_from_spec, spec_from_file_location
import json
from pathlib import Path
import unittest

spec = spec_from_file_location("preview_firebase_config", Path(__file__).with_name("preview-firebase-config.py"))
config = module_from_spec(spec)
spec.loader.exec_module(config)


class RegularFinalizePreviewConfigTest(unittest.TestCase):
    def test_default_off_or_exact_pinned_opt_in_without_disabling_images(self):
        base = json.dumps(config.FIXED | {"apiKey": "AIza" + "a" * 35})
        approved = dict(publication_origin=config.NATIVE_VISIBILITY_ORIGIN,
                        regular_publication="required",
                        firestore_expert_visibility="true", firestore_expert_image_paging="true")
        for flag in (None, "", "false"):
            result = config.make_client_config(base, **approved, regular_finalize=flag)
            self.assertIs(result["enableRegularPublicationReceipts"], True)
            self.assertIs(result["enableRegularFinalization"], True)
            self.assertIs(result["enableFirestoreExpertImagePaging"], True)
            self.assertNotIn("enableRegularDurableWakeReceipt", result)
        for change in ({"regular_publication": None}, {"publication_origin": "https://wrong.example.com"}):
            with self.assertRaises(ValueError):
                config.make_client_config(base, **(approved | change), regular_finalize="true")
        result = config.make_client_config(base, **approved, regular_finalize="true")
        self.assertIs(result["enableRegularDurableWakeReceipt"], True)
        self.assertIs(result["enableFirestoreExpertImagePaging"], True)
        self.assertEqual(result["regularFinalizationOrigin"], config.NATIVE_VISIBILITY_ORIGIN)
