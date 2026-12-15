#!/usr/bin/env python3
"""Offline, read-only gate for two candidate APKs; no keys, devices or network."""
import argparse
import hashlib
from pathlib import Path
import re
import subprocess
import tempfile
import zipfile

HOST = "com.alroy.pointify"
PREVIEW_HOST = "com.alroy.pointify.preview"
PREVIEW_CERT = "5ed9ec9592fec30042bae9b576120d7052b0acdf487f5d33d40b97830fe440fa"
COMPANION = "com.alroy.pointify.enabler"
ENGINE = "Lcom/alroy/pointify/engine/"
RESULT = ENGINE + "EngineResult;"
REQUIRED = {
    ENGINE + "EnablerStatus;": {
        ("isActive", "()Z", "PUBLIC", "STATIC"),
        ("isSupported", "()Z", "PUBLIC", "STATIC"),
    },
    ENGINE + "SamsungEngine;": {
        ("getAvailable", "()Z", "PUBLIC"),
        ("apply", "(Landroid/view/PointerIcon;)" + RESULT, "PUBLIC"),
        ("restore", "()" + RESULT, "PUBLIC"),
    },
    ENGINE + "EngineResult$Failed;": {
        ("<init>", "(Ljava/lang/String;)V", "PUBLIC"),
    },
    ENGINE + "EngineResult$Submitted;": {
        ("INSTANCE", ENGINE + "EngineResult$Submitted;", "PUBLIC", "STATIC", "FINAL"),
    },
}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def run(tool, *args):
    return subprocess.run(
        [str(tool), *map(str, args)], check=True, capture_output=True,
        text=True, timeout=120,
    ).stdout


def fingerprint(value):
    result = re.sub(r"[:\s]", "", value).lower()
    require(re.fullmatch(r"[0-9a-f]{64}", result), "Invalid SHA-256 fingerprint")
    return result


def verify_signer(apk, expected, java, apksig_jar):
    verifier = Path(__file__).with_name("VerifyCandidate.java")
    print(run(java, "--class-path", apksig_jar, verifier, apk, expected).strip())


def verify_manifest(output, package, target):
    actual = re.search(r"(?m)^package: name='([^']+)'", output)
    minimum = re.search(r"(?m)^sdkVersion:'(\d+)'", output)
    sdk = re.search(r"(?m)^targetSdkVersion:'(\d+)'", output)
    require(actual and actual.group(1) == package, "Wrong application ID: " + package)
    require(minimum and minimum.group(1) == "29", "Unexpected min SDK: " + package)
    require(sdk and sdk.group(1) == str(target), "Unexpected target SDK: " + package)
    require(not re.search(r"(?m)^application-debuggable\b", output), "Debuggable APK: " + package)


def read_members(output):
    """Read dexdump plain class definitions, not reference tables."""
    classes = {}
    owner = name = descriptor = None
    for line in output.splitlines():
        match = re.match(r"\s*Class descriptor\s*:\s*'([^']+)'", line)
        if match:
            owner = match.group(1)
            classes.setdefault(owner, [])
            name = descriptor = None
            continue
        match = re.match(r"\s*name\s*:\s*'([^']+)'", line)
        if match:
            name = match.group(1)
            descriptor = None
            continue
        match = re.match(r"\s*type\s*:\s*'([^']+)'", line)
        if match:
            descriptor = match.group(1)
            continue
        match = re.match(r"\s*access\s*:\s*0x[0-9a-fA-F]+\s*\(([^)]*)\)", line)
        if match and owner and name and descriptor:
            classes[owner].append((name, descriptor, set(match.group(1).split())))
            name = descriptor = None
    return classes


def verify_abi(classes):
    for owner, required in REQUIRED.items():
        observed = classes.get(owner, [])
        print("DEX ABI " + owner + ": " + repr([
            (name, descriptor, sorted(flags))
            for name, descriptor, flags in observed
            if name in {entry[0] for entry in required}
        ]))
        for name, descriptor, *flags in sorted(required):
            require(
                any(n == name and d == descriptor and set(flags) <= access
                    for n, d, access in classes.get(owner, [])),
                "Missing retained ABI: " + owner + " " + name + " " + descriptor,
            )


def inspect_dex(apk, dexdump):
    classes = {}
    with zipfile.ZipFile(apk) as archive, tempfile.TemporaryDirectory() as temp:
        dex = [name for name in archive.namelist() if re.fullmatch(r"classes(?:[2-9]|[1-9][0-9]+)?\.dex", name)]
        require(bool(dex) and len(dex) == len(set(dex)), "Missing or duplicate DEX")
        for name in dex:
            path = Path(temp) / name
            path.write_bytes(archive.read(name))
            for owner, members in read_members(run(dexdump, "-l", "plain", path)).items():
                require(owner not in classes, "Duplicate class definition: " + owner)
                classes[owner] = members
    verify_abi(classes)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", type=Path, required=True)
    parser.add_argument("--preview-host", type=Path)
    parser.add_argument("--companion", type=Path, required=True)
    parser.add_argument("--cert-sha256", required=True, help="Approved PUBLIC certificate SHA-256; never a key")
    parser.add_argument("--java", default="java")
    parser.add_argument("--apksig-jar", type=Path, required=True)
    parser.add_argument("--aapt2", required=True)
    parser.add_argument("--dexdump", required=True)
    args = parser.parse_args()
    expected = fingerprint(args.cert_sha256)
    for path, package, target in [(args.host, HOST, 37), (args.companion, COMPANION, 36)]:
        verify_signer(path, expected, args.java, args.apksig_jar)
        verify_manifest(run(args.aapt2, "dump", "badging", path), package, target)
        with path.open("rb") as artifact:
            print(package + " SHA256=" + hashlib.file_digest(artifact, "sha256").hexdigest())
    inspect_dex(args.host, args.dexdump)
    if args.preview_host is not None:
        verify_signer(args.preview_host, fingerprint(PREVIEW_CERT), args.java, args.apksig_jar)
        verify_manifest(run(args.aapt2, "dump", "badging", args.preview_host), PREVIEW_HOST, 37)
        inspect_dex(args.preview_host, args.dexdump)
    print("PASS: exact packages, SDKs, signer pin and retained host DEX ABI; runtime NOT verified")


if __name__ == "__main__":
    try:
        main()
    except subprocess.CalledProcessError as error:
        raise SystemExit("FAIL: SDK verifier/tool exited " + str(error.returncode)
                         + "\n" + (error.stderr or "")[-4000:])
    except (ValueError, OSError, subprocess.SubprocessError, zipfile.BadZipFile) as error:
        raise SystemExit("FAIL: " + str(error))
