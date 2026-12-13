"""Produce the sole shared binary fixture fed to desktop and Android C replay."""
from base64 import b64decode
from hashlib import sha256
from io import BytesIO
import json
from pathlib import Path
import sys

from PIL import Image

SUBJECTS = {"fire": 1, "flame": 2}


def main(path, target):
    manifest = json.loads(path.read_text())
    with target.open("wb") as output:
        for family, _, digest, encoded in manifest:
            data = b64decode(encoded, validate=True)
            assert sha256(data).hexdigest() == digest
            image = Image.open(BytesIO(data))
            assert image.mode == "RGBA" and image.size == (18, 18)
            output.write(bytes((SUBJECTS.get(family, 0),)))
            output.write(image.tobytes())


if __name__ == "__main__":
    main(Path(sys.argv[1]), Path(sys.argv[2]))
