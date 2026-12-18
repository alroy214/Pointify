#!/usr/bin/env python3
"""Compose a source-only named cursor candidate from an explicitly pinned Preview rules export."""
import argparse
from hashlib import sha256
from pathlib import Path
import re

from compose_preview_deletion_rules import exactly_once, indent, require, top_block

HERE = Path(__file__).resolve().parent
FRAGMENT = HERE / "firebase-spark-named-private-backup.rules.inc"
LEGACY = "match /pointifyPrivateBackups/{uid}/snapshots/current"
LEGACY_PREPARATION = "match /pointifyPrivateBackups/{uid} {"
PREPARATION_CHILD = "match /snapshots/{snapshot} {"
PREPARATION_GET = "        allow get: if nativeAppDeletionPending(uid);"
PREPARATION_LIST = "        allow list: if nativeAppDeletionPending(uid) && page(100);"
LEGACY_GET_AND_DELETE = "      allow get, delete: if privateBackupOwner(uid);"
AUTH_SIGNATURE = "function nativeAuthReservationValid("
AUTH_ANCHOR = "        && prog.createdAtMs == data.createdAtMs && prog.clientReceipt == data.clientReceipt"
ABSENCE = "        && !exists(/databases/$(database)/documents/pointifyPrivateBackups/$(data.uid)/snapshots/named)"
CATCHALL = re.compile(r"(?m)^    match /\{[^\n{}/]+=\*\*\} \{[^\n]*$")


def compose(source_bytes, pinned_sha):
    require(re.fullmatch(r"[0-9a-f]{64}", pinned_sha) is not None
            and sha256(source_bytes).hexdigest() == pinned_sha, "Rules export digest mismatch")
    source = source_bytes.decode("utf-8")
    require("\r" not in source and "service cloud.firestore {" in source, "Unexpected rules format")
    fragment = FRAGMENT.read_text(encoding="utf-8").strip() + "\n"
    for name in re.findall(r"(?m)^function (\w+)\(", fragment):
        require(re.search(rf"(?m)^\s*function {re.escape(name)}\(", source) is None,
                f"Named profile helper already present: {name}")
    paths = re.findall(r"(?m)^\s*match (/pointifyPrivateBackups[^\n]+)\s+\{", source)
    require(paths == [LEGACY.removeprefix("match "), "/pointifyPrivateBackups/{uid}"],
            "Unexpected private backup authorization paths for the active Preview contract")
    for guard in ("nativeErasureOrdinaryReadAllowed", "nativeErasureOrdinaryWriteAllowed",
                  "nativeErasureFenceMatches", "nativeErasureGenerationPath", "privateBackupOwner",
                  "nativeAppDeletionPending"):
        top_block(source, f"function {guard}(", "    ")
    legacy = top_block(source, LEGACY, "    ")
    require("allow read" not in legacy and "nativeErasureOrdinaryWriteAllowed(uid)" in legacy,
            "Legacy read/write fencing does not match the expected source")
    revised = exactly_once(
        legacy,
        LEGACY_GET_AND_DELETE,
        "      allow get: if privateBackupOwner(uid) && namedPrivateLegacyProofAllowed(uid);\n"
        "      allow delete: if privateBackupOwner(uid);",
        "legacy erasure proof predicate",
    )
    source = exactly_once(source, legacy, revised, "legacy backup scope")
    preparation = top_block(source, LEGACY_PREPARATION, "    ")
    child = top_block(preparation, PREPARATION_CHILD, "      ")
    revised_child = exactly_once(
        child, PREPARATION_GET,
        # Exclude the named leaf before calling any inherited worker rule.
        # Evaluating its overlapping operation lookup can deny ordinary named GETs.
        "        allow get: if snapshot != 'named' && nativeAppDeletionPending(uid);",
        "legacy preparation metadata GET",
    )
    revised_child = exactly_once(
        revised_child, PREPARATION_LIST,
        "        allow list: if nativeAppDeletionPending(uid) && page(100)\n"
        "          && (!exists(namedPrivateBackupPath(uid)) || namedPrivatePreparing(uid));",
        "legacy preparation metadata LIST",
    )
    require(revised_child.count("allow ") == 3 and "snapshot == 'current'" in revised_child,
            "Unexpected preparation backup permissions")
    revised_preparation = exactly_once(preparation, child, revised_child, "preparation backup leaf match")
    source = exactly_once(source, preparation, revised_preparation, "legacy preparation namespace")
    terminal = top_block(source, AUTH_SIGNATURE, "    ")
    require(ABSENCE.strip() not in terminal, "Named terminal fence already present")
    patched = exactly_once(terminal, AUTH_ANCHOR, AUTH_ANCHOR + "\n" + ABSENCE, "native terminal reservation")
    source = exactly_once(source, terminal, patched, "native terminal reservation validator")
    catch = list(CATCHALL.finditer(source))
    require(len(catch) == 1, "Expected a unique top-level catch-all")
    pos = catch[0].start()
    candidate = source[:pos] + indent(fragment) + "\n" + source[pos:]
    require(candidate.count("match /pointifyPrivateBackups/") == 3, "Unexpected private backup match count")
    return candidate.encode("utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--active", type=Path, required=True)
    parser.add_argument("--sha256", required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    require(args.active.resolve() != args.output.resolve(), "Never overwrite the reviewed source")
    candidate = compose(args.active.read_bytes(), args.sha256)
    with args.output.open("xb") as output:
        output.write(candidate)
    print(f"Prepared source only: {len(candidate)} bytes SHA-256 {sha256(candidate).hexdigest()}")


if __name__ == "__main__":
    main()
