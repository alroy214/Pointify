#!/usr/bin/env python3
"""Enforce the Pointify #95 installable artifact budget and data-pack separation."""
import argparse
from pathlib import Path
import zipfile

MAX_APK_BYTES = 7_500_000
FORBIDDEN_WEIGHTS = (".onnx", ".gguf", ".safetensors", ".tflite", ".ort")
FORBIDDEN_STOCK_ENGINES = {"libonnxruntime.so", "libonnxruntime4j_jni.so", "libpointify_expert_probe.so"}


def verify(apk):
    actual = apk.stat().st_size
    if not 0 < actual <= MAX_APK_BYTES:
        raise SystemExit(f"Pointify #95 APK exceeds the 7.5 MB ceiling ({actual:,} bytes)")
    with zipfile.ZipFile(apk) as archive:
        names = archive.namelist()
        if len(set(names)) != len(names):
            raise SystemExit("Duplicate APK entries")
        if any(n.lower().endswith(FORBIDDEN_WEIGHTS) for n in names):
            raise SystemExit("Expert model weights must remain in the optional pack")
        if any(n.startswith("lib/") and n.rsplit("/", 1)[-1] in FORBIDDEN_STOCK_ENGINES for n in names):
            raise SystemExit("Unexpected stock Expert runtime in the installable APK")
    print(f"Pointify #95 APK: {actual:,} bytes / {MAX_APK_BYTES:,} maximum")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    verify(parser.parse_args().apk)
