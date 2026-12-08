import importlib.util
from pathlib import Path
import tempfile
import unittest
from PIL import Image, ImageDraw
spec=importlib.util.spec_from_file_location("control",Path(__file__).with_name("verify-d6-control.py"))
control=importlib.util.module_from_spec(spec)
spec.loader.exec_module(control)

class ControlTest(unittest.TestCase):
    def fixture(self, root, scaled=True, restored=True):
        bg=Image.new("RGB",(320,640),"white")
        bg.save(root/"00-no-mouse.png")
        for phase in ("original","control-scaled","control-restored"):
            for i in range(1,4):
                im=bg.copy()
                factor=2 if (phase=="control-scaled" and scaled) or (phase=="control-restored" and not restored) else 1
                x,y=150+i*3,320
                points=[(0,0),(0,19),(5,14),(12,19),(15,16),(8,10),(16,10)]
                ImageDraw.Draw(im).polygon([(x+a*factor,y+b*factor) for a,b in points],fill="black")
                im.save(root/f"{phase}-{i}.png")
    def test_positive(self):
        with tempfile.TemporaryDirectory() as t:
            p=Path(t); self.fixture(p); control.verify(p)
    def test_no_reload(self):
        with tempfile.TemporaryDirectory() as t:
            p=Path(t); self.fixture(p,scaled=False)
            with self.assertRaises(AssertionError): control.verify(p)
    def test_no_restore(self):
        with tempfile.TemporaryDirectory() as t:
            p=Path(t); self.fixture(p,restored=False)
            with self.assertRaises(AssertionError): control.verify(p)
if __name__=="__main__": unittest.main()
