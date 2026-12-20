"""Credential-free audit of the exact already-public signed Preview 1262."""
from hashlib import file_digest
from pathlib import Path
import sys
from zipfile import ZipFile

SHA = "a8fff717d6e090a84e1c5fa9712c60d631bd53f3f055039767ef0f0b7adc5c84"
NATIVE_ASSET = "assets/pointify-community-preview.json"


def has_native_config(apk):
    """Inspect the entry name only; existence is necessary, not sufficient."""
    with ZipFile(apk) as archive:
        return sum(entry.filename == NATIVE_ASSET and not entry.is_dir()
                   and 1 <= entry.file_size <= 65_536 for entry in archive.infolist()) == 1


if __name__ == "__main__":
    apk = Path(sys.argv[1])
    with apk.open("rb") as stream:
        exact = file_digest(stream, "sha256").hexdigest() == SHA
    print(f"exact_apk_sha256={str(exact).lower()}")
    if not exact:
        raise SystemExit(1)
    print(f"native_community_config_entry={str(has_native_config(apk)).lower()}")
