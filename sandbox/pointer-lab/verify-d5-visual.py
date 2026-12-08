"""Fail closed on missing/unchanged/wrong cursor or failed visual restoration."""
import sys
from pathlib import Path
from PIL import Image

def require(ok, message):
    if not ok:
        raise AssertionError(message)

def rgb(path):
    with Image.open(path) as image:
        return image.convert("RGB")

def measure(image, background):
    require(image.size == background.size, "Frame dimensions changed")
    w, h = image.size
    x0, x1, y0, y1 = w//4, 3*w//4, h//3, 3*h//4
    pix, bg = image.load(), background.load()
    mask, ring, cross = set(), set(), set()
    for y in range(y0,y1):
        for x in range(x0,x1):
            r,g,b = pix[x,y]
            if max(abs(v-u) for v,u in zip((r,g,b),bg[x,y])) <= 30:
                continue
            mask.add((x,y))
            if r >= 180 and g <= 90 and b >= 110: ring.add((x,y))
            if r <= 90 and g >= 145 and b >= 180: cross.add((x,y))
    def normalized(points):
        if not points: return set(), (0,0)
        left, top = min(x for x,y in points), min(y for x,y in points)
        return {(x-left,y-top) for x,y in points}, (max(x for x,y in points)-left+1,max(y for x,y in points)-top+1)
    shape, extent = normalized(mask)
    return shape,extent,ring,cross

def iou(a,b):
    return len(a&b)/max(1,len(a|b))

def verify(directory):
    background = rgb(directory/"00-no-mouse.png")
    def phase(name):
        return [measure(rgb(directory/f"{name}-{i}.png"),background) for i in range(1,4)]
    originals = phase("original")
    for shape,(w,h),ring,cross in originals:
        require(70 <= len(shape) <= 600 and 8 <= w <= 35 and 8 <= h <= 35, "Baseline arrow missing or noisy")
        require(len(ring)<10 and len(cross)<10, "Baseline contains test colors")
    for name in ("ring","cross"):
        for i,(shape,extent,ring,cross) in enumerate(phase(name),1):
            expected, other = (ring,cross) if name=="ring" else (cross,ring)
            count=len(expected)
            print(name,i,"colored_pixels",count,"wrong_color",len(other),"extent",extent,flush=True)
            require(count>=100 and len(other)<10, f"{name} frame {i}: expected colored cursor not visible")
            require(max(iou(shape,a[0]) for a in originals)<0.65, f"{name} frame {i}: unchanged arrow")
        for i,(shape,extent,ring,cross) in enumerate(phase("restored-"+name),1):
            score=max(iou(shape,a[0]) for a in originals)
            print("restored",name,i,"arrow_iou",score,"colors",len(ring),len(cross),flush=True)
            require(score>=0.85 and len(ring)<10 and len(cross)<10, f"{name} restore frame {i}: stock arrow not restored")
    print("VISUAL_GATE_PASS=true",flush=True)

if __name__ == "__main__":
    verify(Path(sys.argv[1]))
