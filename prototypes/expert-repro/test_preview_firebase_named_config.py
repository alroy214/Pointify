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


if __name__ == "__main__":
    unittest.main()
