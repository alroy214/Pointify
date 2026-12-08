"""Positive control: prove stock pointer scale reload and exact visual rollback."""
import importlib.util
from pathlib import Path
import sys
spec = importlib.util.spec_from_file_location("gate", Path(__file__).with_name("verify-d5-visual.py"))
gate = importlib.util.module_from_spec(spec)
spec.loader.exec_module(gate)

def verify(directory):
    bg=gate.rgb(directory/"00-no-mouse.png")
    def phase(name):
        return [gate.measure(gate.rgb(directory/f"{name}-{i}.png"),bg) for i in range(1,4)]
    original=phase("original")
    for shape,(w,h),ring,cross in original:
        gate.require(70<=len(shape)<=600 and 8<=w<=35 and 8<=h<=35 and len(ring)<10 and len(cross)<10,"Invalid original arrow")
    max_w=max(a[1][0] for a in original)
    max_h=max(a[1][1] for a in original)
    max_area=max(len(a[0]) for a in original)
    for i,(shape,(w,h),ring,cross) in enumerate(phase("control-scaled"),1):
        print("scale",i,"extent",(w,h),"baseline_max",(max_w,max_h),"area",len(shape),flush=True)
        gate.require(w>=1.35*max_w and h>=1.35*max_h and len(shape)>=1.5*max_area and w<=3*max_w and h<=3*max_h and len(ring)<10 and len(cross)<10,"Stock pointer did not visibly scale")
    for i,(shape,extent,ring,cross) in enumerate(phase("control-restored"),1):
        score=max(gate.iou(shape,a[0]) for a in original)
        print("control restored",i,"arrow_iou",score,flush=True)
        gate.require(score>=0.85 and len(ring)<10 and len(cross)<10,"Stock scale rollback not visible")
    print("STOCK_SCALE_CONTROL_PASS=true",flush=True)

if __name__=="__main__":
    verify(Path(sys.argv[1]))
