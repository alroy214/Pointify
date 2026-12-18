import unittest
from unittest.mock import Mock, patch

from materialize_firebase_gallery import APPLY_GATE, PROJECT, run


class MaterializerGateTest(unittest.TestCase):
    def test_refuses_live_or_unapproved_writes_before_loading_adc(self):
        adc, provider = Mock(), Mock()
        attempts = (
            ("other-project", {"GOOGLE_CLOUD_PROJECT": "other-project", APPLY_GATE: "1"}),
            (PROJECT, {"GOOGLE_CLOUD_PROJECT": PROJECT}),
            (PROJECT, {"GOOGLE_CLOUD_PROJECT": PROJECT, APPLY_GATE: "1", "FIRESTORE_EMULATOR_HOST": "localhost:1"}),
        )
        for project, env in attempts:
            with self.subTest(project=project), self.assertRaises(ValueError):
                run(project, apply=True, env=env, adc=adc, firestore=provider)
        adc.assert_not_called()
        provider.assert_not_called()

    @patch("materialize_firebase_gallery.project_current_preview_gallery")
    def test_only_explicit_guarded_apply_writes_and_output_is_aggregate(self, projector):
        projector.return_value = {"candidates": 2, "retired": 1, "applied": False, "ignored": "private"}
        adc, provider = Mock(), Mock()
        env = {"GOOGLE_CLOUD_PROJECT": PROJECT}
        out = run(PROJECT, apply=False, env=env, adc=adc, firestore=provider)
        self.assertFalse(projector.call_args.kwargs["apply"])
        self.assertNotIn("ignored", out)
        env[APPLY_GATE] = "1"
        run(PROJECT, apply=True, env=env, adc=adc, firestore=provider)
        self.assertTrue(projector.call_args.kwargs["apply"])
        provider.assert_called_with(PROJECT, oauth_token=adc.return_value)
