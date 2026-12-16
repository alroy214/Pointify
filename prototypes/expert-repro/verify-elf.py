#!/usr/bin/env python3
"""Require the private loader contract, not a device/runtime readiness claim."""
import argparse
from pathlib import Path
import re
import subprocess

SYMBOLS = {
    "Java_com_alroy_pointify_designer_offline_SdTurboCpu_generateRgbNative",
    "Java_com_alroy_pointify_designer_offline_SdTurboCpu_cancelNative",
}
PLATFORM_LIBS = {"libc.so", "libdl.so", "libm.so"}


def require(value, message):
    if not value:
        raise ValueError(message)


def readelf(*args):
    return subprocess.check_output(["readelf", *args], text=True)


def verify(path):
    require(path.is_file() and not path.is_symlink(), "Expected a locally built regular file")
    elf = readelf("-hW", "-lW", "-dW", str(path))
    require(re.search(r"(?m)^\s*Class:\s*ELF64\s*$", elf), "Expected ELF64")
    require(re.search(r"(?m)^\s*Type:\s*DYN\s+\(Shared object file\)", elf), "Expected JNI shared object")
    require(re.search(r"(?m)^\s*Machine:\s*AArch64\s*$", elf), "Expected ARM64")
    require("Requesting program interpreter" not in elf, "Unexpected executable interpreter")
    loads = re.findall(r"(?m)^\s*LOAD\s+.+?\s+(0x[\da-f]+)\s*$", elf)
    require(loads and all(int(value, 16) >= 16384 for value in loads), "16 KiB alignment failed")
    deps = set(re.findall(r"\(NEEDED\).*?\[([^\]]+)\]", elf))
    require("libc.so" in deps and deps <= PLATFORM_LIBS, "Unexpected JNI runtime dependency")
    require("(RPATH)" not in elf and "(RUNPATH)" not in elf, "Unexpected runtime search path")
    require(re.search(r"\(SONAME\).*?\[libpointify_expert_probe\.so\]", elf), "Unexpected SONAME")
    exports = {
        fields[7].split("@")[0]
        for row in readelf("--dyn-syms", "-W", str(path)).splitlines()
        if len(fields := row.split()) >= 8 and fields[0].endswith(":") and fields[6] not in ("UND", "ABS")
        and fields[4] in ("GLOBAL", "WEAK")
    }
    require(exports == SYMBOLS, "Unexpected JNI exports")
    print(f"ELF64 ARM64, {len(loads)} 16 KiB-aligned LOAD segments, {len(exports)} expected JNI exports")


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("library", type=Path)
    verify(cli.parse_args().library)
