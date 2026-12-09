#!/usr/bin/env python3
"""Verify packaged updater separation without installing or signing either APK."""
import argparse
import re
import subprocess
from pathlib import Path
from zipfile import ZipFile

UPDATER_ID = "com.alroy.pointify.UPDATER_ENABLED"
UPDATER_SERVICE = "com.alroy.pointify.AppUpdateJob"
UPDATER_PERMISSIONS = {
    "android.permission.INTERNET",
    "android.permission.ACCESS_NETWORK_STATE",
    "android.permission.POST_NOTIFICATIONS",
}
GITHUB_UPDATER_MARKERS = (
    b"Lcom/alroy/pointify/AppUpdateJob;",
    b"https://api.github.com/repos/alroy214/Pointify/releases",
    b"https://github.com/alroy214/Pointify/releases",
)
# Supplemental only: R8 may rename and inline classes. Source-set exclusion plus
# the merged manifest and packaged resource table are the primary boundaries.
GALAXY_FORBIDDEN_DEX_MARKERS = GITHUB_UPDATER_MARKERS + (
    b"Lcom/alroy/pointify/CustomReleaseManifest;",
    b"Lcom/alroy/pointify/CustomUpdateSource;",
    b"Unsupported custom release manifest",
    b"Invalid custom update source",
    b"Invalid custom download URL",
)
RESOURCE_ENTRY = re.compile(
    r"^[ 	]*resource[ 	]+0x[0-9a-fA-F]{8}[ 	]+"
    r"(?:[\w.]+:)?([\w]+)/([\w.]+)(?=[ 	]|$)", re.MULTILINE
)


def dump(aapt2, *args):
    return subprocess.check_output([aapt2, "dump", *args], text=True)


def updater_strings(resources):
    entries = RESOURCE_ENTRY.findall(resources)
    if not entries:
        raise ValueError("Unable to read the packaged resource table.")
    return {name for kind, name in entries if kind == "string" and name.startswith("updates_")}


def validate(channel, manifest, resources, apk_dex):
    updater_resources = updater_strings(resources)
    permissions = {p for p in UPDATER_PERMISSIONS if f'"{p}"' in manifest}
    service = UPDATER_SERVICE in manifest
    controls = UPDATER_ID in manifest and re.search(
        re.escape(UPDATER_ID) + r'[^\n]*\n[^\n]*=true\s*$', manifest, re.MULTILINE
    )
    if channel == "galaxy":
        if service or UPDATER_ID in manifest or permissions:
            raise ValueError("Galaxy Store APK contains updater manifest metadata, service, or permissions.")
        if '"android.permission.REQUEST_INSTALL_PACKAGES"' in manifest:
            raise ValueError("Galaxy Store APK requests permission to install external apps.")
        if updater_resources:
            names = ", ".join(sorted(updater_resources))
            raise ValueError(f"Galaxy Store APK contains updater string resources: {names}.")
        if any(marker in apk_dex for marker in GALAXY_FORBIDDEN_DEX_MARKERS):
            raise ValueError("Galaxy Store APK contains updater DEX markers.")
    elif not (service and controls and permissions == UPDATER_PERMISSIONS and
              "updates_title" in updater_resources and
              all(m in apk_dex for m in GITHUB_UPDATER_MARKERS)):
        raise ValueError("GitHub APK is missing expected updater components, permissions, or resources.")


def verify(args):
    badging = dump(args.aapt2, "badging", args.apk)
    identity = re.search(
        r"^package: name='([^']+)' versionCode='([^']+)' versionName='([^']+)'",
        badging, re.MULTILINE
    )
    if not identity or identity.groups() != (args.package, args.version_code, args.version):
        raise ValueError("APK identity does not match the declared package and version.")
    manifest = dump(args.aapt2, "xmltree", args.apk, "--file", "AndroidManifest.xml")
    resources = dump(args.aapt2, "resources", args.apk)
    with ZipFile(args.apk) as archive:
        files = [x for x in archive.namelist() if re.fullmatch(r"classes\d*\.dex", x)]
        if not files or archive.testzip() is not None:
            raise ValueError("APK is unreadable or contains no DEX.")
        dex = b"".join(archive.read(x) for x in files)
        if args.channel == "galaxy":
            with open(args.apk, "rb") as fh:
                fh.seek(archive.start_dir - 16)
                signed_v2_or_later = fh.read(16) == b"APK Sig Block 42"
            signed_v1 = any(re.match(r"^META-INF/.*\.(RSA|DSA|EC|SF)$", x, re.I) for x in archive.namelist())
            if args.signed and not signed_v2_or_later:
                raise ValueError("Galaxy Store signed output must have an APK signing block.")
            if not args.signed and (signed_v2_or_later or signed_v1):
                raise ValueError("Galaxy Store build input must be unsigned.")
    validate(args.channel, manifest, resources, dex)
    print(f"Verified {args.channel} {args.package} {args.version} ({args.version_code}).")


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("channel", choices=("github", "galaxy"))
    p.add_argument("aapt2")
    p.add_argument("apk", type=Path)
    p.add_argument("version")
    p.add_argument("version_code")
    p.add_argument("--package", default="com.alroy.pointify")
    p.add_argument("--signed", action="store_true",
                   help="Check presence of the APK signing block; verify its certificate separately.")
    args = p.parse_args()
    if args.signed and args.channel != "galaxy":
        p.error("--signed is only for the Galaxy Store post-signing check")
    verify(args)


if __name__ == "__main__":
    main()
