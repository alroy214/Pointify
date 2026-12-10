#!/usr/bin/env python3
"""Stage only the pinned CPU runtime needed by #95 and verify its unsigned-for-distribution APK."""
import argparse
from hashlib import file_digest, sha256
from pathlib import Path
import re
import runpy
import shutil
import subprocess
import tempfile
import zipfile

ORT_AAR_SHA = "82048d1f462218adae4ba76477089ab0ba76093d84f733540066db1a8ba6b827"
ORT_NOTICE_DIR = "assets/licenses/pointify-expert"
ORT_FILES = ("libonnxruntime.so", "libonnxruntime4j_jni.so")
SPRITE_ORT_SO_SHA = {
    "libonnxruntime.so": "e40f09d07dc53726b8bfbf48a7907673b8f86718a057655a62790a39874a7302",
    "libonnxruntime4j_jni.so": "2cc3f16ab527959a81b572adebcfb71a25ea4b8547c9b92d705b423e9c822d39",
}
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


def sprite_entries():
    stage = runpy.run_path(str(Path(__file__).with_name("stage-embedded-sprite.py")))
    prefix = "assets/pointify-expert-sprites"
    notice = "assets/licenses/pointify-expert-sprites"
    files = stage["FILES"]
    return {
        f"{prefix}/model.onnx": files["m-p1/model.onnx"],
        f"{prefix}/vocab.json": files["vocab.json"],
        f"{prefix}/palette.bin": files["palette.bin"],
        f"{notice}/mini-pixel-art-LICENSE.txt": files["LICENSE"],
        f"{notice}/mini-pixel-art-NOTICE.txt": files["NOTICE"],
        f"{notice}/onnxruntime-license.txt": stage["ORT_LICENSE"],
        f"{notice}/onnxruntime-third-party.txt": stage["ORT_NOTICE"],
    }


def verify_sprite_assets(archive, names, downloadable=False):
    entries = sprite_entries()
    if downloadable:
        entries = {name: pin for name, pin in entries.items() if "onnxruntime-" not in name and not name.endswith(".onnx")}
    for entry, (size, digest) in entries.items():
        if names.count(entry) != 1 or archive.getinfo(entry).file_size != size:
            raise SystemExit(f"Missing or duplicated pinned sprite asset: {entry}")
        with archive.open(entry) as stream:
            if file_digest(stream, "sha256").hexdigest() != digest:
                raise SystemExit(f"Incorrect pinned sprite checksum: {entry}")
    if any(n.endswith(f"/{PROBE}") for n in names):
        raise SystemExit("Old SD-Turbo native probe must not accompany the sprite engine")


def verify_downloadable_native(archive, names, tmp):
    lib = "lib/arm64-v8a/libpointify_sprite.so"
    if [n for n in names if n.endswith("/libpointify_sprite.so")] != [lib]:
        raise SystemExit("Expected the sole ARM64 native sprite runtime")
    if any(n.endswith(f"/{old}") for n in names for old in ORT_FILES):
        raise SystemExit("Optional sprite mode may not bring the full ONNX Runtime")
    info = archive.getinfo(lib)
    if info.compress_type != zipfile.ZIP_DEFLATED or info.file_size >= 250_000:
        raise SystemExit("Native sprite runtime is not safely compressed or exceeded the narrow expected budget")
    output = Path(tmp) / "libpointify_sprite.so"
    output.write_bytes(archive.read(lib))
    verify_native(output)


def verify_apk(apk, baseline, tools, firebase_config=None, embedded_sprite=False, downloadable=False):
    subprocess.run([str(tools / "zipalign"), "-c", "-P", "16", "4", str(apk)], check=True)
    subprocess.run([str(tools / "apksigner"), "verify", str(apk)], check=True)
    badging = subprocess.check_output([str(tools / "aapt2"), "dump", "badging", str(apk)], text=True)
    if not badging.startswith("package: name='com.alroy.pointify.preview' ") or "application-debuggable" in badging:
        raise SystemExit("Expected the ordinary, minified Pointify Preview package")
    if apk.stat().st_size >= baseline.stat().st_size:
        raise SystemExit("Optimized Preview exceeds the existing debug size gate")
    if downloadable and apk.stat().st_size > 7_500_000:
        raise SystemExit("Downloadable Expert Preview exceeds the hard 7.5 MB cap")
    with zipfile.ZipFile(apk) as archive, tempfile.TemporaryDirectory() as tmp:
        names = archive.namelist()
        allowed_models = {"assets/pointify-expert-sprites/model.onnx"} if embedded_sprite else set()
        if {n for n in names if n.lower().endswith(NO_MODELS)} != allowed_models:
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
        if embedded_sprite or downloadable:
            verify_sprite_assets(archive, names, downloadable)
        if downloadable:
            verify_downloadable_native(archive, names, tmp)
        for lib in () if downloadable else ORT_FILES if embedded_sprite else (*ORT_FILES, PROBE):
            entry = f"lib/{ARM}/{lib}"
            if [n for n in names if n.endswith(f"/{lib}")] != [entry]:
                raise SystemExit(f"Expected only an ARM64 Expert library: {lib}")
            if archive.getinfo(entry).compress_type != zipfile.ZIP_DEFLATED:
                raise SystemExit(f"Expert native library was not compressed: {lib}")
            output = Path(tmp) / lib
            output.write_bytes(archive.read(entry))
            verify_native(output)
            if embedded_sprite and sha256(output.read_bytes()).hexdigest() != SPRITE_ORT_SO_SHA[lib]:
                raise SystemExit(f"Incorrect pinned Android ORT checksum: {lib}")
        for notice in () if embedded_sprite or downloadable else (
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
    sprite = verification.add_mutually_exclusive_group()
    sprite.add_argument("--embedded-sprite", action="store_true")
    sprite.add_argument("--downloadable-sprite", action="store_true")
    args = parser.parse_args()
    if args.command == "stage":
        stage(args.products, args.output)
    else:
        verify_apk(
            args.apk, args.baseline, args.tools, args.firebase_config, args.embedded_sprite, args.downloadable_sprite
        )


if __name__ == "__main__":
    main()
