#!/usr/bin/env python3
"""Check a local private build, without installing, disclosing or publishing it."""
import argparse
from hashlib import file_digest, sha256
from pathlib import Path
import re
import subprocess
import zipfile

NATIVE_NAMES = {
    "libpointify_expert_probe.so",
    "libonnxruntime.so",
    "libonnxruntime4j_jni.so",
}
PRIVATE_PACKAGE = "com.alroy.pointify.preview.expertlab"
WEIGHT_EXTENSIONS = (".gguf", ".onnx", ".tflite", ".safetensors")


def verify(apk, tools, native):
    for tool, args in (
        ("zipalign", ["-c", "-P", "16", "4", str(apk)]),
        ("apksigner", ["verify", "--verbose", str(apk)]),
    ):
        subprocess.run([str(tools / tool), *args], check=True)
    badging = subprocess.check_output([str(tools / "aapt2"), "dump", "badging", str(apk)], text=True)
    if not re.search(rf"(?m)^package: name='{re.escape(PRIVATE_PACKAGE)}'", badging):
        raise SystemExit("Wrong package identity")
    min_sdk = re.search(r"(?m)^(?:minSdkVersion|sdkVersion):'29'$", badging)
    if "application-debuggable" not in badging or not min_sdk:
        raise SystemExit("Expected the isolated API29+ debug package")
    with zipfile.ZipFile(apk) as package:
        paths = package.namelist()
        libs = {p.removeprefix("lib/arm64-v8a/") for p in paths if p.startswith("lib/arm64-v8a/")}
        if not NATIVE_NAMES <= libs:
            raise SystemExit("Missing ARM64 native runtime")
        if any(p.endswith(".so") and not p.startswith("lib/arm64-v8a/") for p in paths):
            raise SystemExit("Unexpected packaged ABI")
        reject = [
            p for p in paths
            if p.lower().endswith(WEIGHT_EXTENSIONS)
            or p.lower().endswith(("pointify-community-preview.json", "google-services.json", "firebase_config.json"))
        ]
        if reject:
            raise SystemExit("Unexpected weight or Firebase configuration in APK")
        contents = package.read("lib/arm64-v8a/libpointify_expert_probe.so")
        with native.open("rb") as expected:
            if sha256(contents).hexdigest() != file_digest(expected, "sha256").hexdigest():
                raise SystemExit("Packaged probe differs from the verified build input")
    with apk.open("rb") as stream:
        print(f"Private {PRIVATE_PACKAGE} APK: {apk.stat().st_size} bytes, SHA-256 {file_digest(stream, 'sha256').hexdigest()}")


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("apk", type=Path)
    cli.add_argument("build_tools", metavar="BUILD_TOOLS", type=Path)
    cli.add_argument("native", type=Path)
    args = cli.parse_args()
    verify(args.apk, args.build_tools, args.native)
