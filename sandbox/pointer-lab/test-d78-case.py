import importlib.util
from pathlib import Path
import tempfile
import unittest
spec=importlib.util.spec_from_file_location("fixtures",Path(__file__).with_name("test-d5-visual.py"))
fixtures=importlib.util.module_from_spec(spec)
spec.loader.exec_module(fixtures)
spec=importlib.util.spec_from_file_location("case",Path(__file__).with_name("verify-d78-case.py"))
case=importlib.util.module_from_spec(spec)
spec.loader.exec_module(case)
class CaseTest(unittest.TestCase):
    def test_positive(self):
        with tempfile.TemporaryDirectory() as t:
            p=Path(t); fixtures.GateTest().fixture(p)
            self.assertEqual(case.verify(p,"ring","ring"),0)
    def test_no_change(self):
        with tempfile.TemporaryDirectory() as t:
            p=Path(t); fixtures.GateTest().fixture(p,"ring")
            self.assertEqual(case.verify(p,"ring","ring"),2)
    def test_failed_restore(self):
        with tempfile.TemporaryDirectory() as t:
            p=Path(t); fixtures.GateTest().fixture(p,"restored-cross")
            self.assertEqual(case.verify(p,"cross","cross"),3)
if __name__=="__main__": unittest.main()
