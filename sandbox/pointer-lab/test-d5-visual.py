import importlib.util
from pathlib import Path
import tempfile
import unittest
from PIL import Image, ImageDraw

spec=importlib.util.spec_from_file_location("gate",Path(__file__).with_name("verify-d5-visual.py"))
gate=importlib.util.module_from_spec(spec)
spec.loader.exec_module(gate)

class GateTest(unittest.TestCase):
    def fixture(self, root, bad=None):
        bg=Image.new("RGB",(320,640),"white")
        bg.save(root/"00-no-mouse.png")
        for phase in ("original","ring","cross","restored-ring","restored-cross"):
            for i in range(1,4):
                im=bg.copy()
                d=ImageDraw.Draw(im)
                x,y=150+i*3,320
                kind=phase
                if bad==phase: kind="original" if phase in ("ring","cross") else "ring"
                if kind=="ring": d.ellipse((x-20,y-20,x+20,y+20),outline=(255,0,180),width=6)
                elif kind=="cross":
                    d.rectangle((x-4,y-20,x+4,y+20),fill=(0,230,255))
                    d.rectangle((x-20,y-4,x+20,y+4),fill=(0,230,255))
                else: d.polygon([(x,y),(x,y+19),(x+5,y+14),(x+12,y+19),(x+15,y+16),(x+8,y+10),(x+16,y+10)],fill="black")
                im.save(root/f"{phase}-{i}.png")
    def test_positive(self):
        with tempfile.TemporaryDirectory() as tmp:
            p=Path(tmp); self.fixture(p); gate.verify(p)
    def test_unchanged_arrow_fails(self):
        with tempfile.TemporaryDirectory() as tmp:
            p=Path(tmp); self.fixture(p,"ring")
            with self.assertRaises(AssertionError): gate.verify(p)
    def test_restore_failure_fails(self):
        with tempfile.TemporaryDirectory() as tmp:
            p=Path(tmp); self.fixture(p,"restored-cross")
            with self.assertRaises(AssertionError): gate.verify(p)
    def test_missing_frame_fails(self):
        with tempfile.TemporaryDirectory() as tmp:
            p=Path(tmp); self.fixture(p); (p/"ring-2.png").unlink()
            with self.assertRaises(FileNotFoundError): gate.verify(p)
if __name__=="__main__": unittest.main()
