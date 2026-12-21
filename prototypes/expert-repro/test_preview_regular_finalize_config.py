from importlib.util import module_from_spec, spec_from_file_location
import json
from pathlib import Path
import unittest

spec = spec_from_file_location("preview_firebase_config", Path(__file__).with_name("preview-firebase-config.py"))
config = module_from_spec(spec)
spec.loader.exec_module(config)


class RegularFinalizePreviewConfigTest(unittest.TestCase):
    def test_default_off_or_exact_pinned_opt_in(self):
        base = json.dumps(config.FIXED | {"apiKey": "AIza" + "a" * 35})
        for flag in (None, "", "false"):
            result = config.make_client_config(base, publication_origin=config.NATIVE_VISIBILITY_ORIGIN,
                                               regular_finalize=flag)
            self.assertNotIn("enableRegularPublicationReceipts", result)
            self.assertNotIn("enableRegularFinalization", result)
        for origin in (None, "https://wrong.example.com"):
            with self.assertRaises(ValueError):
                config.make_client_config(base, publication_origin=origin, regular_finalize="true")
        result = config.make_client_config(base, publication_origin=config.NATIVE_VISIBILITY_ORIGIN,
                                           regular_finalize="true")
        self.assertIs(result["enableRegularPublicationReceipts"], True)
        self.assertIs(result["enableRegularFinalization"], True)
        self.assertEqual(result["expertPublicationOrigin"], config.NATIVE_VISIBILITY_ORIGIN)
