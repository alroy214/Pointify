from hashlib import sha256
from pathlib import Path
from struct import pack
import subprocess

from recipe_noise import sample

seeds = list(range(64)) + [2147483647, 2147483648, 4294967294, 4294967295]
home = Path(__file__).resolve().parent
android_jvm = subprocess.check_output(
    ["java", "-cp", str(home / "classes"), "RecipeNoiseParity", *map(str, seeds)]
)
worker = b"".join(pack(">1024f", *sample(seed)) for seed in seeds)
assert android_jvm == worker
assert sha256(worker).hexdigest() == "aeeca98ddd72f99f2a2ee142e4e5305af60f1f87ec7eedf0686dbfeffd89c6e2"
print(f"{len(seeds)} seeds, {len(seeds) * 1024} identical noise samples")
