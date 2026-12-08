"""Inspect both optimized Preview APKs and report the Community isolation delta."""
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
    print("Ordinary and opt-in Preview manifest isolation checks passed")
    print("Added Community permissions:", ", ".join(added))
    print("Ordinary optimized APK:", normal.stat().st_size, "bytes")
    print("Community optimized APK:", optional.stat().st_size, "bytes")
    print("APK delta:", optional.stat().st_size - normal.stat().st_size, "bytes")
    print("Manifest and ZIP-entry inspection only; not a complete DEX or runtime audit.")


if __name__ == "__main__":
    main()
