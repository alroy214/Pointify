"""Deterministic package-isolation tests; no Android runtime or signing required."""

import importlib.util
from pathlib import Path
import unittest


SPEC = importlib.util.spec_from_file_location(
    "apk_distribution", Path(__file__).with_name("verify-apk-distribution.py")
)
apk = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(apk)

# AAPT2 2.20-14792394 output from linking a small real resources.arsc fixture.
CLEAN_RESOURCES = """Binary APK
Package name=com.alroy.pointify id=7f
  type string id=01 entryCount=1
    resource 0x7f010000 string/app_name
      () "Pointify"
"""
CUSTOM_ENTRY = """    resource 0x7f010001 string/updates_custom_url
      () "Updater"
"""
GITHUB_ENTRY = """    resource 0x7f010001 string/updates_title
      () "App updates"
"""
CONTROLS = f'A: android:name="{apk.UPDATER_ID}"\nA: android:value=true\n'
GITHUB_MANIFEST = (
    CONTROLS
    + f'A: android:name="{apk.UPDATER_SERVICE}"\n'
    + "".join(f'A: android:name="{permission}"\n' for permission in apk.UPDATER_PERMISSIONS)
)
GITHUB_DEX = b"\x00".join(apk.GITHUB_UPDATER_MARKERS)


class DistributionVerificationTest(unittest.TestCase):
    def test_galaxy_accepts_unrelated_resources_even_if_text_rementions_marker(self):
        resources = CLEAN_RESOURCES.replace('"Pointify"', '"Discuss string/updates_custom_url"')
        apk.validate("galaxy", "", resources, b"classes without updater")

    def test_galaxy_rejects_an_updater_string_without_any_dex_or_manifest_markers(self):
        for prefix in ("", "com.alroy.pointify:"):
            with self.subTest(prefix=prefix):
                resources = CLEAN_RESOURCES + CUSTOM_ENTRY.replace("string/", prefix + "string/")
                with self.assertRaisesRegex(ValueError, "updater string resources: updates_custom_url"):
                    apk.validate("galaxy", "", resources, b"stripped classes")

    def test_galaxy_rejects_disabled_metadata_or_service(self):
        for manifest in (
            CONTROLS.replace("=true", "=false"),
            f'A: android:name="{apk.UPDATER_SERVICE}"\n',
        ):
            with self.subTest(manifest=manifest):
                with self.assertRaisesRegex(ValueError, "updater manifest"):
                    apk.validate("galaxy", manifest, CLEAN_RESOURCES, b"")

    def test_galaxy_can_keep_generic_permissions_for_local_features(self):
        manifest = "".join(f'A: android:name="{p}"\n' for p in apk.UPDATER_PERMISSIONS)
        apk.validate("galaxy", manifest, CLEAN_RESOURCES, b"")
        with self.assertRaisesRegex(ValueError, "updater manifest"):
            apk.validate("galaxy", manifest + CONTROLS, CLEAN_RESOURCES, b"")

    def test_galaxy_keeps_install_permission_gate(self):
        manifest = 'A: android:name="android.permission.REQUEST_INSTALL_PACKAGES"\n'
        with self.assertRaisesRegex(ValueError, "permission to install external apps"):
            apk.validate("galaxy", manifest, CLEAN_RESOURCES, b"")

    def test_galaxy_rejects_custom_dex_markers_without_other_evidence(self):
        for marker in (
            b"Lcom/alroy/pointify/CustomReleaseManifest;",
            b"Lcom/alroy/pointify/CustomUpdateSource;",
            b"Unsupported custom release manifest",
        ):
            with self.subTest(marker=marker):
                with self.assertRaisesRegex(ValueError, "updater DEX markers"):
                    apk.validate("galaxy", "", CLEAN_RESOURCES, b"header\0" + marker + b"\0tail")

    def test_resource_dump_format_must_be_recognized(self):
        with self.assertRaisesRegex(ValueError, "Unable to read"):
            apk.validate("galaxy", "", "Unknown output format", b"")

    def test_github_positive_and_resources_negative_control(self):
        apk.validate("github", GITHUB_MANIFEST, CLEAN_RESOURCES + GITHUB_ENTRY, GITHUB_DEX)
        with self.assertRaisesRegex(ValueError, "missing expected updater"):
            apk.validate("github", GITHUB_MANIFEST, CLEAN_RESOURCES, GITHUB_DEX)


if __name__ == "__main__":
    unittest.main()
