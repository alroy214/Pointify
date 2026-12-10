#!/usr/bin/env python3
"""Stage verified local inputs to an isolated embedded-sprite engineering build.

Never downloads or publishes anything. The source tree does not contain weights.
"""
import argparse
from hashlib import file_digest
from pathlib import Path
import shutil
import zipfile

FILES = {
    "m-p1/model.onnx": (
        17_670_779, "9463bbafc304d173488a736bfc1dac7c407883d8b792a5968fdb40637428e747"
    ),
    "palette.bin": (12_291, "c847f2c7a43df1354a77813c5dc68a2cefbcac211b0ac4159d7d91480a990650"),
    "vocab.json": (192_974, "a4568a00cc140e9b321f26a31bbed91dd15e9a664fa3f65b90e269d228456178"),
    "LICENSE": (1_065, "6806b35915e66f01e18e3506c3df06c6c0e1f26d50456952da16f3cddd9b1d58"),
    "NOTICE": (907, "6bdf6f3f24fc192e257cdd6d03dabb54914430c40408c05678f8bd53e90c76d7"),
}
ORT = (
    30_241_654, "82048d1f462218adae4ba76477089ab0ba76093d84f733540066db1a8ba6b827",
)
ORT_LICENSE = (1_073, "2f07c72751aed99790b8a4869cf2311df85a860b22ded05fa22803587a48922c")
ORT_NOTICE = (326_866, "e9e90971a8e75a9a8ac0c6412e29c1202d079998389915aa485f46c816c3b4cc")


def verify(file, expected):
    size, sha = expected
    if file.is_symlink() or file.stat().st_size != size:
        raise SystemExit(f"Unexpected model/runtime file identity: {file.name}")
    with file.open("rb") as stream:
        if file_digest(stream, "sha256").hexdigest() != sha:
            raise SystemExit(f"Unexpected model/runtime checksum: {file.name}")


def main():
    p = argparse.ArgumentParser(description=__doc__)
    for name in ("model_root", "ort_aar", "ort_license", "ort_notice", "new_output"):
        p.add_argument(name, type=Path)
    a = p.parse_args()
    for name, expected in FILES.items():
        verify(a.model_root / name, expected)
    verify(a.ort_aar, ORT)
    verify(a.ort_license, ORT_LICENSE)
    verify(a.ort_notice, ORT_NOTICE)

    a.new_output.mkdir(mode=0o700)
    model_assets = a.new_output / "assets" / "pointify-expert-sprites"
    notice_assets = a.new_output / "assets" / "licenses" / "pointify-expert-sprites"
    android_libs = a.new_output / "jniLibs" / "arm64-v8a"
    for d in (model_assets, notice_assets, android_libs):
        d.mkdir(parents=True)
    for name in ("m-p1/model.onnx", "vocab.json", "palette.bin"):
        shutil.copyfile(a.model_root / name, model_assets / Path(name).name)
    for name in ("LICENSE", "NOTICE"):
        shutil.copyfile(a.model_root / name, notice_assets / f"mini-pixel-art-{name}.txt")
    shutil.copyfile(a.ort_license, notice_assets / "onnxruntime-license.txt")
    shutil.copyfile(a.ort_notice, notice_assets / "onnxruntime-third-party.txt")
    with zipfile.ZipFile(a.ort_aar) as aar:
        for name in ("libonnxruntime.so", "libonnxruntime4j_jni.so"):
            (android_libs / name).write_bytes(aar.read(f"jni/arm64-v8a/{name}"))
        (a.new_output / "onnxruntime-android.jar").write_bytes(aar.read("classes.jar"))


if __name__ == "__main__":
    main()
