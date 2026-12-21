import json
from pathlib import Path
import runpy
import unittest


class PreviewFirebaseNamedConfigTest(unittest.TestCase):
    def test_named_profiles_require_explicit_trusted_packaging_flag(self):
        config = runpy.run_path(str(Path(__file__).with_name("preview-firebase-config.py")))
        values = {**config["FIXED"], "apiKey": "AIza" + "z" * 35}
        make = config["make_client_config"]
        self.assertNotIn("enableNamedCursorProfiles", make(json.dumps(values)))
        self.assertNotIn("enableNamedCursorProfiles", make(json.dumps(values), named_cursor_profiles="false"))
        self.assertIs(True, make(json.dumps(values), named_cursor_profiles="true")["enableNamedCursorProfiles"])
        with self.assertRaises(ValueError):
            make(json.dumps(values), named_cursor_profiles="yesplease")
        with self.assertRaises(ValueError):
            make(json.dumps({**values, "enableNamedCursorProfiles": True}))

    def test_expert_visibility_requires_exact_opt_in_not_raw_client_config(self):
        config = runpy.run_path(str(Path(__file__).with_name("preview-firebase-config.py")))
        values = {**config["FIXED"], "apiKey": "AIza" + "z" * 35}
        make = config["make_client_config"]
        key = "enableFirestoreExpertVisibility"
        raw = json.dumps(values)
        for disabled in (None, "", "false"):
            with self.subTest(flag=disabled):
                self.assertNotIn(key, make(raw, firestore_expert_visibility=disabled))
        enabled = make(raw, firestore_expert_visibility="true")
        self.assertIs(True, enabled[key])
        self.assertEqual(make(raw), {name: value for name, value in enabled.items() if name != key})
        for malformed in ("TRUE", " true", "yes", True):
            with self.subTest(flag=malformed), self.assertRaises(ValueError):
                make(raw, firestore_expert_visibility=malformed)
        with self.assertRaises(ValueError):
            make(json.dumps({**values, key: True}))

    def test_expert_paging_requires_exact_opt_in_and_direct_firestore(self):
        config = runpy.run_path(str(Path(__file__).with_name("preview-firebase-config.py")))
        values = {**config["FIXED"], "apiKey": "AIza" + "z" * 35}
        make = config["make_client_config"]
        key = "enableFirestoreExpertImagePaging"
        raw = json.dumps(values)
        direct = {"firestore_expert_visibility": "true"}
        baseline = make(raw, **direct)
        for disabled in (None, "", "false"):
            with self.subTest(flag=disabled):
                self.assertEqual(
                    baseline, make(raw, firestore_expert_image_paging=disabled, **direct)
                )
        enabled = make(raw, firestore_expert_image_paging="true", **direct)
        self.assertEqual({**baseline, key: True}, enabled)
        with self.assertRaises(ValueError):
            make(raw, firestore_expert_image_paging="true")
        for malformed in ("TRUE", " true", "yes", True):
            with self.subTest(flag=malformed), self.assertRaises(ValueError):
                make(raw, firestore_expert_image_paging=malformed, **direct)
        with self.assertRaises(ValueError):
            make(json.dumps({**values, key: True}), **direct)


if __name__ == "__main__":
    unittest.main()
