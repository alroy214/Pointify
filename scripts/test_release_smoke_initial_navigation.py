"""Offline regression for the initial release-smoke navigation recovery."""
import ast
from itertools import chain, repeat
from pathlib import Path
import re
import subprocess
from types import SimpleNamespace
import unittest
import xml.etree.ElementTree as ET


class InitialNavigationRecoveryTest(unittest.TestCase):
    def setUp(self):
        source = Path(__file__).with_name("release-smoke.py")
        tree = ast.parse(source.read_text())
        names = {"matches", "dismiss_pixel_launcher_anr", "LauncherRecovery", "wait_for",
                 "navigation_tab_selected", "bottom_match_bounds", "tap",
                 "settings_in_navigation", "launch"}
        definitions = [node for node in tree.body
                       if isinstance(node, (ast.FunctionDef, ast.ClassDef)) and node.name in names]
        self.assertEqual({node.name for node in definitions}, names)
        self.calls = []
        self.package = "com.alroy.pointify.preview"
        self.ns = {"PACKAGE": self.package, "ACTIVITY": self.package + "/com.alroy.pointify.MainActivity",
                   "re": re, "subprocess": subprocess, "ET": ET, "adb": self.adb,
                   "time": SimpleNamespace(sleep=lambda _: None)}
        exec(compile(ast.Module(body=definitions, type_ignores=[]), str(source), "exec"), self.ns)
        self.recovery = self.ns["LauncherRecovery"]()

    def adb(self, *args):
        self.calls.append(args)
        return "Status: ok" if args[:3] == ("shell", "am", "start") else ""

    def screen(self, *, appearance=False, selected=True, overlay=None, settings=True):
        root = ET.Element("hierarchy")
        home = ET.SubElement(root, "node", package=self.package, selected=str(selected).lower())
        for label in ("Home", "Pointify", "Customize"):
            ET.SubElement(home, "node", package=self.package, text=label, bounds="[0,90][20,100]")
        if settings:
            ET.SubElement(root, "node", package=self.package, text="Settings", bounds="[40,90][60,100]")
        if appearance:
            ET.SubElement(root, "node", package=self.package, text="App appearance", bounds="[0,0][40,20]")
        if overlay:
            ET.SubElement(root, "node", {"package": "android", "resource-id": "android:id/alertTitle",
                                         "text": overlay})
            ET.SubElement(root, "node", {"package": "android", "resource-id": "android:id/aerr_close",
                                         "bounds": "[0,0][10,10]"})
        return root

    def sequence(self, *screens):
        self.reads = 0
        iterator = chain(screens, repeat(screens[-1]))
        def ui():
            self.reads += 1
            return next(iterator)
        self.ns["ui"] = ui

    def first_settings(self):
        return self.ns["wait_for"]("App appearance", restore_settings_after_launcher=True,
                                   recovery=self.recovery, phase="first Settings")

    def restored(self):
        return self.calls.count(("shell", "input", "tap", "50", "95"))

    def test_anr_during_launch_survives_to_first_settings(self):
        home = self.screen()
        appearance = self.screen(appearance=True)
        self.sequence(self.screen(overlay="Pixel Launcher isn't responding"), home, home, appearance)
        self.assertIs(self.ns["launch"](recovery=self.recovery), home)
        self.assertIs(self.first_settings(), appearance)
        self.assertEqual(self.restored(), 1)
        self.assertTrue(self.recovery.restored_settings)

    def test_anr_during_first_settings_restores_once(self):
        appearance = self.screen(appearance=True)
        self.sequence(self.screen(overlay="Pixel Launcher isn't responding"), self.screen(), appearance)
        self.assertIs(self.first_settings(), appearance)
        self.assertEqual(self.restored(), 1)

    def test_no_anr_never_restores_and_exhausts_original_bound(self):
        self.sequence(self.screen())
        with self.assertRaisesRegex(AssertionError, "App appearance"):
            self.first_settings()
        self.assertEqual(self.reads, 13)  # twelve polls plus diagnostic dump
        self.assertEqual(self.restored(), 0)

    def test_wrong_overlay_or_tab_never_restores(self):
        for screen in (self.screen(overlay="Other app isn't responding"), self.screen(selected=False),
                       self.screen(settings=False)):
            with self.subTest(screen=ET.tostring(screen)):
                self.recovery = self.ns["LauncherRecovery"]()
                self.sequence(self.screen(overlay="Pixel Launcher isn't responding"), screen)
                with self.assertRaisesRegex(AssertionError, "App appearance"):
                    self.first_settings()
                self.assertEqual(self.restored(), 0)
                self.assertFalse(self.recovery.restored_settings)

    def test_failed_restoration_never_retries_or_weakens_assertion(self):
        self.sequence(self.screen(overlay="Pixel Launcher isn't responding"), self.screen())
        with self.assertRaisesRegex(AssertionError, "App appearance"):
            self.first_settings()
        self.assertEqual(self.restored(), 1)
        self.assertTrue(self.recovery.restored_settings)
        self.assertEqual(self.reads, 13)

    def test_wrong_anr_is_not_recovered(self):
        self.sequence(self.screen(overlay="Pointify isn't responding"))
        with self.assertRaisesRegex(AssertionError, "App appearance"):
            self.first_settings()
        self.assertFalse(self.recovery.recovered_launcher)
        self.assertEqual(self.restored(), 0)
        self.assertNotIn(("shell", "input", "tap", "5", "5"), self.calls)


if __name__ == "__main__":
    unittest.main()
