"""D7/D8 case gate: report every frame, fail apply and rollback separately."""
import importlib.util
from pathlib import Path
import sys
spec=importlib.util.spec_from_file_location("gate",Path(__file__).with_name("verify-d5-visual.py"))
gate=importlib.util.module_from_spec(spec)
spec.loader.exec_module(gate)

def verify(directory, tag, design):
    bg=gate.rgb(directory/"00-no-mouse.png")
    def phase(name):
        return [gate.measure(gate.rgb(directory/f"{name}-{i}.png"),bg) for i in range(1,4)]
    original=phase("original")
    apply,restore=True,True
    for i,(shape,extent,pink,cyan) in enumerate(phase(tag),1):
        expected,other=(pink,cyan) if design=="ring" else (cyan,pink)
        score=max(gate.iou(shape,a[0]) for a in original)
        ok=len(expected)>=100 and len(other)<10 and score<0.65
        print(tag,i,"expected",len(expected),"other",len(other),"extent",extent,"arrow_iou",score,"pass",ok,flush=True)
        apply=apply and ok
    for i,(shape,extent,pink,cyan) in enumerate(phase("restored-"+tag),1):
        score=max(gate.iou(shape,a[0]) for a in original)
        ok=score>=0.85 and len(pink)<10 and len(cyan)<10
        print("restored-"+tag,i,"arrow_iou",score,"pink",len(pink),"cyan",len(cyan),"pass",ok,flush=True)
        restore=restore and ok
    print("APPLY_PASS="+str(apply).lower(),flush=True)
    print("RESTORE_PASS="+str(restore).lower(),flush=True)
    return 0 if apply and restore else 3 if not restore else 2

if __name__=="__main__":
    sys.exit(verify(Path(sys.argv[1]),sys.argv[2],sys.argv[3]))
