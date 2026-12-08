"""Build deterministic lab-only PNG assets without external dependencies."""
import struct
import zlib
import hashlib
from pathlib import Path

out = Path(__file__).resolve().parent / "app/src/main/assets/frro"
out.mkdir(parents=True, exist_ok=True)

def chunk(tag, data):
    return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xffffffff)

def png(name, pixel):
    side = 96
    raw = b"".join(b"\0" + b"".join(bytes(pixel(x-48, y-48)) for x in range(side)) for y in range(side))
    data = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", side, side, 8, 6, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b"")
    (out / (name + ".png")).write_bytes(data)
    print(name, len(data), hashlib.sha256(data).hexdigest())

png("ring", lambda x,y: (255,0,180,255) if 31**2 <= x*x+y*y <= 41**2 else (0,0,0,0))
png("cross", lambda x,y: (0,230,255,255) if (abs(x)<=5 and abs(y)<=38) or (abs(y)<=5 and abs(x)<=38) else (0,0,0,0))
