#!/usr/bin/env python3
"""Isolated, disposable emulator experiment for Pointify #27."""
import argparse
import os
from pathlib import Path
import shutil
import struct
import subprocess
import tempfile
import zlib

PACKAGE = "com.alroy.pointify.sandbox.overlay"
RESOURCE = "android:drawable/pointer_arrow"


def run(*args, check=True):
    p = subprocess.run([str(a) for a in args], text=True,
                       stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                       timeout=90)
    print("$", " ".join(str(a) for a in args))
    print(p.stdout.rstrip())
    if check and p.returncode:
        raise RuntimeError("Command failed: " + str(args[0]))
    return p


def executable(folder, name):
    for suffix in ("", ".exe", ".bat"):
        candidate = folder / (name + suffix)
        if candidate.is_file():
            return candidate
    raise RuntimeError("Missing SDK tool: " + name)


def version(path):
    import re
    return tuple(int(n) for n in re.findall(r"\d+", path.name))


def sdk_path(value):
    root = value or os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not root:
        raise RuntimeError("Set ANDROID_HOME or pass --sdk.")
    return Path(root)


def make_png(path):
    # 32x32 RGBA: conspicuous magenta ring, transparent center.
    def chunk(kind, body):
        return (struct.pack(">I", len(body)) + kind + body
                + struct.pack(">I", zlib.crc32(kind + body) & 0xffffffff))
    rows = bytearray()
    for y in range(32):
        rows.append(0)
        for x in range(32):
            radius = (x - 15.5)**2 + (y - 15.5)**2
            rows.extend((255, 0, 180, 255) if 70 <= radius <= 180 else (0, 0, 0, 0))
    path.write_bytes(b"\x89PNG\r\n\x1a\n"
                     + chunk(b"IHDR", struct.pack(">IIBBBBB", 32, 32, 8, 6, 0, 0, 0))
                     + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b""))


def build(sdk, destination):
    destination = Path(destination).resolve()
    if destination.exists():
        raise RuntimeError("Refusing to overwrite an existing APK.")
    tools = max((p for p in (sdk / "build-tools").iterdir()
                 if p.is_dir()), key=version)
    platform = max((p for p in (sdk / "platforms").iterdir()
                    if (p / "android.jar").is_file()), key=version)
    aapt = executable(tools, "aapt2")
    align = executable(tools, "zipalign")
    signer = executable(tools, "apksigner")
    keytool = shutil.which("keytool")
    if not keytool:
        raise RuntimeError("JDK keytool is required.")
    with tempfile.TemporaryDirectory(prefix="pointify-sandbox-") as temp:
        root = Path(temp)
        res = root / "res"
        (res / "drawable-mdpi").mkdir(parents=True)
        (res / "xml").mkdir()
        make_png(res / "drawable-mdpi" / "pointify_arrow.png")
        (res / "xml" / "overlays.xml").write_text(
            '<overlay><item target="drawable/pointer_arrow" '
            'value="@drawable/pointify_arrow"/></overlay>', encoding="utf-8")
        manifest = root / "AndroidManifest.xml"
        manifest.write_text(
            '<manifest xmlns:android="http://schemas.android.com/apk/res/android" '
            'package="' + PACKAGE + '" android:versionCode="1" android:versionName="0.1">'
            '<application android:hasCode="false" android:label="Pointify Pointer Sandbox"/>'
            '<overlay android:targetPackage="android" android:isStatic="false" '
            'android:resourcesMap="@xml/overlays"/></manifest>', encoding="utf-8")
        compiled, raw, aligned = (root / p for p in ("compiled.zip", "raw.apk", "aligned.apk"))
        run(aapt, "compile", "--dir", res, "-o", compiled)
        run(aapt, "link", "-I", platform / "android.jar", "--manifest", manifest,
            "--min-sdk-version", "30", "--target-sdk-version", "35",
            "--auto-add-overlay", "-o", raw, compiled)
        run(align, "-f", "4", raw, aligned)
        # Ephemeral throwaway key; never use Pointify production credentials.
        key = root / "sandbox.jks"
        run(keytool, "-genkeypair", "-keystore", key, "-storepass", "sandbox-only",
            "-keypass", "sandbox-only", "-alias", "sandbox", "-keyalg", "RSA",
            "-keysize", "2048", "-validity", "30", "-dname", "CN=Pointify Sandbox")
        destination.parent.mkdir(parents=True, exist_ok=True)
        run(signer, "sign", "--ks", key, "--ks-pass", "pass:sandbox-only",
            "--key-pass", "pass:sandbox-only", "--out", destination, aligned)
        run(signer, "verify", "--verbose", destination)
    print("Sandbox overlay APK:", destination)


def adb_command(sdk, serial):
    adb = executable(sdk / "platform-tools", "adb")
    if not serial:
        raise RuntimeError("Pass an explicit --serial from adb devices.")
    return lambda *args, **kwargs: run(adb, "-s", serial, *args, **kwargs)


def prop(adb, name):
    return adb("shell", "getprop", name).stdout.strip()


def probe(adb):
    for name in ("ro.build.version.sdk", "ro.build.type", "ro.product.manufacturer",
                 "ro.kernel.qemu"):
        prop(adb, name)
    adb("shell", "id")
    adb("shell", "cmd", "overlay", "help", check=False)
    adb("shell", "cmd", "overlay", "list", "--user", "0", "android", check=False)
    adb("shell", "cmd", "overlay", "lookup", "--verbose", "--user", "0",
        "android", RESOURCE, check=False)


def experiment(adb, serial, apk, noninteractive=False):
    if (not serial.startswith("emulator-") or prop(adb, "ro.kernel.qemu") != "1"
            or prop(adb, "ro.build.type") not in ("userdebug", "eng")):
        raise RuntimeError("Writes are restricted to disposable userdebug/eng Android emulators.")
    if int(prop(adb, "ro.build.version.sdk")) < 30:
        raise RuntimeError("This RRO experiment requires API 30+.")
    if adb("shell", "am", "get-current-user").stdout.strip() != "0":
        raise RuntimeError("Only emulator user 0 is supported.")
    if adb("shell", "pm", "path", PACKAGE, check=False).returncode == 0:
        raise RuntimeError("Existing sandbox overlay found. Inspect and clean it manually first.")
    if not Path(apk).is_file():
        raise RuntimeError("Build the sandbox overlay APK first.")
    print("This APK was built in a private temporary directory. Use a discardable snapshot.")
    if noninteractive and adb("shell", "wm", "density").stdout.strip() != "Physical density: 160":
        raise RuntimeError("Automated bitmap trial requires default mdpi emulator.")
    if not noninteractive:
        input("Record baseline pointer on Home and Settings; press Enter to install test overlay: ")
    baseline = adb("shell", "cmd", "overlay", "lookup", "--user", "0", "android", RESOURCE).stdout.strip()
    print("BASELINE:", baseline)
    attempted = False
    try:
        attempted = True
        adb("install", str(Path(apk).resolve()))
        adb("shell", "cmd", "overlay", "enable", "--user", "0", PACKAGE)
        adb("shell", "cmd", "overlay", "list", "--user", "0", "android")
        active = adb("shell", "cmd", "overlay", "lookup", "--user", "0",
                     "android", RESOURCE).stdout.strip()
        state = adb("shell", "cmd", "overlay", "dump", "--user", "0", PACKAGE).stdout
        changed = active != baseline
        print("LOOKUP_CHANGED=" + str(changed).lower())
        if "STATE_ENABLED" not in state or not changed or "pointify_arrow" not in active:
            raise RuntimeError("Overlay not enabled or replacement resource not resolved")
        if not noninteractive:
            input("Move real mouse across Home, Settings and text/resize fields. "
                  "Record actual cursor visually, then press Enter to restore: ")
    finally:
        if attempted:
            for command in (("shell", "cmd", "overlay", "disable", "--user", "0", PACKAGE),
                            ("uninstall", PACKAGE),
                            ("shell", "pm", "path", PACKAGE),
                            ("shell", "cmd", "overlay", "lookup", "--verbose", "--user", "0",
                             "android", RESOURCE)):
                try:
                    adb(*command, check=False)
                except Exception as exc:
                    print("Cleanup verification error:", exc)
            package_result = adb("shell", "pm", "path", PACKAGE, check=False)
            listing = adb("shell", "cmd", "overlay", "list", "--user", "0", "android").stdout
            restored = adb("shell", "cmd", "overlay", "lookup", "--user", "0", "android", RESOURCE).stdout.strip() == baseline
            removed = not any(line.startswith("package:") for line in package_result.stdout.splitlines()) and PACKAGE not in listing
            print("REMOVED=" + str(removed).lower())
            print("BASELINE_RESTORED=" + str(restored).lower())
            if not removed or not restored:
                raise RuntimeError("Cleanup unverified; discard emulator.")
            print("Resource restored. Visual pointer state is not measured in automated mode.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sdk")
    parser.add_argument("--serial")
    sub = parser.add_subparsers(dest="command", required=True)
    b = sub.add_parser("build")
    b.add_argument("--apk", default="pointify-sandbox-overlay.apk")
    sub.add_parser("probe")
    e = sub.add_parser("experiment")
    e.add_argument("--noninteractive", action="store_true")
    args = parser.parse_args()
    sdk = sdk_path(args.sdk)
    if args.command == "build":
        build(sdk, args.apk)
    elif args.command == "probe":
        probe(adb_command(sdk, args.serial))
    else:
        with tempfile.TemporaryDirectory(prefix="pointify-experiment-") as temp:
            apk = Path(temp) / "sandbox.apk"
            build(sdk, apk)
            experiment(adb_command(sdk, args.serial), args.serial, apk, args.noninteractive)


if __name__ == "__main__":
    main()
