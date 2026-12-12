"""Inspect both optimized Preview APKs and report the Community isolation delta."""
import json
import pathlib
import re
import subprocess
import sys
import zipfile


def dump(aapt, *args):
    return subprocess.check_output([aapt, "dump", *args], text=True)


def permissions(report):
    return set(re.findall(r"uses-permission(?:-sdk-23)?: name='([^']+)'", report))


def inspect(aapt, apk):
    badging = dump(aapt, "badging", str(apk))
    manifest = dump(aapt, "xmltree", str(apk), "AndroidManifest.xml")
    package = re.search(r"^package: name='([^']+)'", badging, re.MULTILINE)
    if package is None:
        raise ValueError("Missing APK package")
    with zipfile.ZipFile(apk) as archive:
        files = archive.namelist()
        suspicious = [name for name in files if name.rsplit("/", 1)[-1].lower() in {
            "google-services.json", "service-account.json", "serviceaccount.json"
        }]
    if suspicious:
        raise ValueError("Unexpected configuration file in APK: " + repr(suspicious))
    return package.group(1), permissions(badging), manifest


def verify_client_config(normal_apk, opt_in_apk):
    asset = "assets/pointify-community-preview.json"
    with zipfile.ZipFile(normal_apk) as archive:
        if asset in archive.namelist():
            raise ValueError("Ordinary Preview contains Community client configuration")
    with zipfile.ZipFile(opt_in_apk) as archive:
        config = json.loads(archive.read(asset))
    expected = {
        "projectId": "pointify-community-preview",
        "appId": "1:124314541334:android:84676963672f6145518437",
        "senderId": "124314541334",
        "webClientId": "124314541334-m05dmnk99gl0j798e3sdqdic103mgbgm.apps.googleusercontent.com",
    }
    if set(config) != set(expected) | {"apiKey"} or any(config.get(k) != v for k, v in expected.items()):
        raise ValueError("Unexpected Community Preview client configuration")
    if not re.fullmatch(r"AIza[A-Za-z0-9_-]{30,}", config.get("apiKey", "")):
        raise ValueError("Missing Firebase client API key")
    print("Community client configuration is present only in the opt-in APK")


def validate(normal, opt_in):
    package, normal_permissions, normal_manifest = normal
    optional_package, optional_permissions, optional_manifest = opt_in
    if package != "com.alroy.pointify.preview" or optional_package != package:
        raise ValueError("Expected two Preview APKs")
    if "android.permission.INTERNET" in normal_permissions:
        raise ValueError("Ordinary Preview unexpectedly requests internet permission")
    if "com.google.firebase" in normal_manifest.lower():
        raise ValueError("Ordinary Preview contains Firebase manifest entries")
    if "android.permission.INTERNET" not in optional_permissions:
        raise ValueError("Community Preview does not declare internet permission")
    if "pointify-community-preview" in normal_manifest or "pointify-community" in normal_manifest:
        raise ValueError("Ordinary Preview contains a Community project identifier")
    return sorted(optional_permissions - normal_permissions)


def self_test():
    normal = ("com.alroy.pointify.preview", {"android.permission.RECEIVE_BOOT_COMPLETED"}, "")
    optional = (normal[0], normal[1] | {"android.permission.INTERNET"}, "firebase")
    assert validate(normal, optional) == ["android.permission.INTERNET"]
    assert permissions("uses-permission: name='android.permission.INTERNET'") == {"android.permission.INTERNET"}
    for invalid in [(normal[0], optional[1], ""), (normal[0], normal[1], "com.google.firebase.provider.FirebaseInitProvider"),
                    ("com.alroy.pointify", normal[1], "")]:
        try:
            validate(invalid, optional)
        except ValueError:
            continue
        raise AssertionError("Invalid ordinary APK was accepted")
    print("Community isolation check fixtures passed")


def main():
    if sys.argv[1:] == ["--self-test"]:
        self_test()
        return
    if len(sys.argv) != 4:
        raise SystemExit("Usage: community-isolation.py AAPT ORDINARY_APK OPT_IN_APK")
    aapt, normal_path, optional_path = sys.argv[1:]
    normal = pathlib.Path(normal_path)
    optional = pathlib.Path(optional_path)
    added = validate(inspect(aapt, normal), inspect(aapt, optional))
    verify_client_config(normal, optional)
    print("Ordinary and opt-in Preview manifest isolation checks passed")
    print("Added Community permissions:", ", ".join(added))
    print("Ordinary optimized APK:", normal.stat().st_size, "bytes")
    print("Community optimized APK:", optional.stat().st_size, "bytes")
    print("APK delta:", optional.stat().st_size - normal.stat().st_size, "bytes")
    with zipfile.ZipFile(optional) as archive:
        dex = [entry for entry in archive.infolist() if re.fullmatch(r"classes\d*\.dex", entry.filename)]
        if not dex:
            raise ValueError("Community candidate contains no DEX")
        print("Community DEX stored bytes:", sum(entry.compress_size for entry in dex))
        print("Community DEX raw bytes:", sum(entry.file_size for entry in dex))
        if any(entry.compress_type != zipfile.ZIP_DEFLATED for entry in dex):
            raise ValueError("Community Preview DEX compression experiment not applied")
    if optional.stat().st_size >= 4_980_000:
        print("::warning::Community Preview exceeds pre-signing 5 MB download budget")
    print("Manifest and ZIP-entry inspection only; not a complete DEX or runtime audit.")


if __name__ == "__main__":
    main()
