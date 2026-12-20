"""Validate fixed public release metadata and identify required APK entry without reading it."""
from hashlib import file_digest
from pathlib import Path
import re
import sys
from zipfile import ZipFile

APK_NAMES = {"Pointify 0.2.32 Preview 1020.apk", "Pointify.0.2.32.Preview.1020.apk"}
ASSET = "assets/pointify-community-preview.json"


def main(apk_file, checksum_file):
    manifest = Path(checksum_file).read_text(encoding="ascii")
    match = re.fullmatch(r"([0-9a-f]{64}) [ *]([^\r\n]+)\r?\n?", manifest)
    if not match or match[2] not in APK_NAMES:
        raise ValueError("Unexpected release checksum-file shape.")
    with Path(apk_file).open("rb") as stream:
        actual = file_digest(stream, "sha256").hexdigest()
    if actual != match[1]:
        raise ValueError("APK did not match the exact published-release checksum.")
    with ZipFile(apk_file) as archive:
        matched = [entry for entry in archive.infolist() if entry.filename == ASSET]
        if len(matched) != 1 or matched[0].is_dir() or not 1 <= matched[0].file_size <= 65_536:
            raise ValueError("Required exact Preview Community asset entry is absent or malformed.")
    print("verified_public_apk_sha256=" + actual)
    print("native_community_config_entry=true")


if __name__ == "__main__":
    main(*sys.argv[1:])
