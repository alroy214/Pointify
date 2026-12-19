"""Prepare an isolated static artifact only after inspecting a signed Preview APK."""
import argparse
import json
from pathlib import Path
import re
import shutil
import subprocess

ROOT = Path(__file__).resolve().parent
PACKAGE = "com.alroy.pointify.preview"
RELATION = "delegate_permission/common.handle_all_urls"


def association(apk, approved_fingerprint):
    checked = subprocess.run(
        ["apksigner", "verify", "--print-certs", str(apk)], check=True,
        capture_output=True, text=True,
    ).stdout
    signer = re.findall(r"(?m)^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]{64})$", checked)
    package = subprocess.run(
        ["apkanalyzer", "manifest", "application-id", str(apk)], check=True,
        capture_output=True, text=True,
    ).stdout.strip()
    if package != PACKAGE or len(signer) != 1 or set(signer[0]) == {"0"}:
        raise ValueError("Expected one valid signer on the verified Pointify PR Preview APK")
    fingerprint = ":".join(signer[0][i:i + 2].upper() for i in range(0, 64, 2))
    if approved_fingerprint != fingerprint:
        raise ValueError("The APK signer does not match the approved Preview certificate")
    return [{"relation": [RELATION], "target": {"namespace": "android_app",
             "package_name": PACKAGE, "sha256_cert_fingerprints": [fingerprint]}}]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("approved_preview_apk", type=Path)
    parser.add_argument("output_directory", type=Path)
    parser.add_argument("--approved-fingerprint", required=True,
                        help="Verified Preview SHA-256 certificate fingerprint (uppercase colon pairs)")
    args = parser.parse_args()
    if not re.fullmatch(r"(?:[0-9A-F]{2}:){31}[0-9A-F]{2}", args.approved_fingerprint):
        parser.error("Expected uppercase colon-separated SHA-256 fingerprint")
    statements = association(args.approved_preview_apk.resolve(strict=True), args.approved_fingerprint)
    output = args.output_directory
    output.mkdir(parents=False, exist_ok=False)
    for name in ("vercel.json", "creator.html", "page.mjs", "profile.mjs"):
        shutil.copyfile(ROOT / name, output / name)
    (output / ".well-known").mkdir()
    (output / ".well-known" / "assetlinks.json").write_text(
        json.dumps(statements, indent=2) + "\n", encoding="utf-8",
    )


if __name__ == "__main__":
    main()
