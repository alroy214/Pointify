#!/usr/bin/env python3
"""Stage only the pinned CPU runtime needed by #95 and verify its unsigned-for-distribution APK."""
import argparse
from hashlib import file_digest
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import zipfile

ORT_AAR_SHA = "82048d1f462218adae4ba76477089ab0ba76093d84f733540066db1a8ba6b827"
ORT_NOTICE_DIR = "assets/licenses/pointify-expert"
ORT_FILES = ("libonnxruntime.so", "libonnxruntime4j_jni.so")
PROBE = "libpointify_expert_probe.so"
ARM = "arm64-v8a"
NO_MODELS = (".gguf", ".onnx", ".safetensors", ".tflite")
NO_FIREBASE_CONFIG = ("pointify-community-preview.json", "firebase_config.json", "google-services.json")


def verify_digest(path, expected):
    with path.open("rb") as file:
        if file_digest(file, "sha256").hexdigest() != expected:
            raise SystemExit(f"Incorrect upstream checksum: {path.name}")


def stage(products, output):
    input_aar = products / "onnxruntime-android.aar"
    verify_digest(input_aar, ORT_AAR_SHA)
    base = Path(__file__).resolve().parent
    probe = products / PROBE
    subprocess.run(["python3", str(base / "verify-elf.py"), str(probe)], check=True)
    output.mkdir(mode=0o700)
    arm = output / "jniLibs" / ARM
    arm.mkdir(parents=True)
    with zipfile.ZipFile(input_aar) as aar:
        (output / "onnxruntime-android.jar").write_bytes(aar.read("classes.jar"))
        for lib in ORT_FILES:
            (arm / lib).write_bytes(aar.read(f"jni/{ARM}/{lib}"))
    shutil.copyfile(probe, arm / PROBE)
    copy_notices(products, output / ORT_NOTICE_DIR)


def copy_notices(products, dest):
    dest.mkdir(parents=True)
    sd = products / "source-build" / "patched"
    notices = {
        "onnxruntime-license.txt": products / "onnxruntime-license.txt",
        "onnxruntime-third-party.txt": products / "onnxruntime-third-party.txt",
        "stable-diffusion-license.txt": sd / "LICENSE",
        "ggml-license.txt": sd / "ggml" / "LICENSE",
        "oniguruma-license.txt": sd / "thirdparty" / "oniguruma" / "COPYING",
        "utf8proc-license.txt": sd / "thirdparty" / "utf8proc" / "LICENSE.md",
        "darts-clone-license.txt": sd / "thirdparty" / "LICENSE.darts_clone.txt",
    }
    for vendor in ("json", "zip", "httplib", "stb"):
        name = f"{vendor}-license.txt"
        notices[name] = products / name
    for name, path in notices.items():
        shutil.copyfile(path, dest / name)

    miniz = (sd / "thirdparty" / "miniz.h").read_text(encoding="utf-8")
    body = miniz.index("Copyright 2013-2014 RAD Game Tools")
    start = miniz.rindex("/***", 0, body)
    end = miniz.index("*/", body) + len("*/")
    (dest / "miniz-license.txt").write_text(miniz[start:end] + "\n", encoding="utf-8")


def verify_native(path):
    result = subprocess.check_output(["readelf", "-hW", "-lW", str(path)], text=True)
    pages = re.findall(r"(?m)^\s*LOAD\s+.+?\s+(0x[\da-f]+)\s*$", result)
    if "AArch64" not in result or not pages or not all(int(p, 16) >= 16384 for p in pages):
        raise SystemExit(f"Unexpected native ABI or ELF alignment: {path.name}")


def verify_apk(apk, baseline, tools, firebase_config=None):
    subprocess.run([str(tools / "zipalign"), "-c", "-P", "16", "4", str(apk)], check=True)
    subprocess.run([str(tools / "apksigner"), "verify", str(apk)], check=True)
    badging = subprocess.check_output([str(tools / "aapt2"), "dump", "badging", str(apk)], text=True)
    if not badging.startswith("package: name='com.alroy.pointify.preview' ") or "application-debuggable" in badging:
        raise SystemExit("Expected the ordinary, minified Pointify Preview package")
    if apk.stat().st_size >= baseline.stat().st_size:
        raise SystemExit("Optimized Preview exceeds the existing debug size gate")
    with zipfile.ZipFile(apk) as archive, tempfile.TemporaryDirectory() as tmp:
        names = archive.namelist()
        if any(n.lower().endswith(NO_MODELS) for n in names):
            raise SystemExit("Model weights cannot be packaged")
        firebase_assets = [n for n in names if n.lower().endswith(NO_FIREBASE_CONFIG)]
        if firebase_config is None:
            if firebase_assets:
                raise SystemExit("Unexpected Firebase configuration")
        else:
            expected = "assets/pointify-community-preview.json"
            if firebase_assets != [expected] or archive.read(expected) != firebase_config.read_bytes():
                raise SystemExit("Expected exactly the verified Preview-only Android client configuration")
        if not any(n.startswith("lib/x86_64/") and n.endswith(".so") for n in names):
            raise SystemExit("Existing x86_64 emulator support is missing")
        for lib in (*ORT_FILES, PROBE):
            entry = f"lib/{ARM}/{lib}"
            if [n for n in names if n.endswith(f"/{lib}")] != [entry]:
                raise SystemExit(f"Expected only an ARM64 Expert library: {lib}")
            if archive.getinfo(entry).compress_type != zipfile.ZIP_DEFLATED:
                raise SystemExit(f"Expert native library was not compressed: {lib}")
            output = Path(tmp) / lib
            output.write_bytes(archive.read(entry))
            verify_native(output)
        for notice in (
            "onnxruntime-license.txt", "onnxruntime-third-party.txt", "stable-diffusion-license.txt",
            "ggml-license.txt", "oniguruma-license.txt", "utf8proc-license.txt", "darts-clone-license.txt",
            "json-license.txt", "zip-license.txt", "httplib-license.txt", "stb-license.txt", "miniz-license.txt",
        ):
            if f"{ORT_NOTICE_DIR}/{notice}" not in names:
                raise SystemExit(f"Missing dependency attribution: {notice}")
    print(f"Pointify Preview measuring {apk.stat().st_size:,} bytes < debug {baseline.stat().st_size:,} bytes.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    staging = sub.add_parser("stage")
    verification = sub.add_parser("verify")
    for name in ("products", "output"):
        staging.add_argument(name, type=Path)
    for name in ("apk", "baseline", "tools"):
        verification.add_argument(name, type=Path)
    verification.add_argument("--firebase-config", type=Path)
    args = parser.parse_args()
    if args.command == "stage":
        stage(args.products, args.output)
    else:
        verify_apk(args.apk, args.baseline, args.tools, args.firebase_config)


if __name__ == "__main__":
    main()
