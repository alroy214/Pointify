"""Compose the full #218 candidate from the verified active Preview Rules bytes.

This only reads local files and writes the requested candidate path. It cannot
publish, mint owner proofs, or establish deployed privileged writer coverage.
"""
import argparse
from hashlib import sha256
from pathlib import Path
import re

ACTIVE_SHA = "8c0dc266c757a452c3ae46c6f661a72e02a75d88efac195b997a631280610d66"
ACTIVE_SIZE = 61450
HERE = Path(__file__).resolve().parent
FRAGMENTS = (
    "firebase-spark-v2-intake-freeze.rules.inc",
    "firebase-spark-owner-publication-count-erasure.rules.inc",
    "firebase-spark-legacy-expert-observer.rules.inc",
    "firebase-spark-auth-attempt.rules.inc",
    "firebase-spark-runtime-inventory.rules.inc",
    "firebase-spark-expert-avatar-erasure.rules.inc",
)


def require(condition, message):
    if not condition:
        raise ValueError(message)


def read(path):
    return path.read_bytes().decode("utf-8")


def indent(section, padding="    "):
    return "".join(padding + line if line.strip() else line for line in section.splitlines(keepends=True))


def exactly_once(source, old, new, name):
    require(bool(old) and source.count(old) == 1, f"Expected one exact {name} anchor")
    return source.replace(old, new, 1)


def top_block(source, signature, padding):
    matches = list(re.finditer(
        rf"(?ms)^{re.escape(padding + signature)}[^\n]*\n.*?^{re.escape(padding)}\}}(?=\n|$)",
        source,
    ))
    require(len(matches) == 1, f"Expected one reviewed {signature} block")
    return matches[0].group()


def replace_top_block(source, staged, signature):
    old = top_block(source, signature, "    ")
    new = indent(top_block(staged, signature, ""), "    ")
    return exactly_once(source, old, new, signature)


def compose_preview(active_bytes, base=HERE):
    require(len(active_bytes) == ACTIVE_SIZE and sha256(active_bytes).hexdigest() == ACTIVE_SHA,
            "The active Preview rule export is not the verified 18:30 baseline")
    source = active_bytes.decode("utf-8")
    fence_signature = "function nativeErasureFenceMatches("
    original_fence = top_block(source, fence_signature, "    ")
    require("\r" not in source and "service cloud.firestore" in source, "Not the verified Rules source format")
    old_generation = read(base / "deploy" / "reviewed-active-current-generation.rules.inc")
    new_generation = read(base / "firebase-spark-current-generation-erasure.rules.inc")
    # Match the last deployed cleanup scope and replace it, never add an OR grant in parallel.
    old_stripped = old_generation.strip() + "\n"
    candidates = {indent(old_stripped), "".join("    " + line for line in old_stripped.splitlines(keepends=True))}
    anchors = [candidate for candidate in candidates if source.count(candidate) == 1]
    require(len(anchors) == 1, "Expected one known formatting of the deployed jobs/quotas")
    old_fragment = anchors[0]
    new_fragment = indent(new_generation.strip() + "\n")
    source = exactly_once(source, old_fragment, new_fragment, "deployed jobs/reviews/quotas")

    staged_intake = read(base / "firebase-spark-native-erasure-intake.rules.inc")
    # Preserve the live fence function and ordinary-writer controls; replace
    # only the admission predicate and opaque completion receipt GET.
    admission_signature = "function nativeErasureValidRequest("
    admission = top_block(source, admission_signature, "    ")
    extra = "\n".join(indent(top_block(staged_intake, signature, ""), "    ") for signature in (
        "function nativeErasureFreshRequestOwner(",
        "function nativeErasurePreparingRequest(",
    ))
    source = exactly_once(source, admission, extra + "\n\n" + admission, "preparation intake helpers")
    source = replace_top_block(source, staged_intake, admission_signature)
    source = replace_top_block(source, staged_intake, "match /communityAccountErasureOperations/")
    source = replace_top_block(source, staged_intake, "match /communityAccountErasureClientReceipts/")
    require("fence.writerFenceContract == 'pointify-native-erasure-all-writers-v1'" in source,
            "Writer coverage guard not preserved")

    # Firestore ALLOW predicates are ORed. Splice into the existing recipe
    # CREATE predicate itself, or prove its exact existing immutable-marker guard.
    recipe_blocks = re.findall(
        r"(?ms)^    match /expertRecipeRequests/\{uid\}/slots/\{slot\} \{[^\n]*\n.*?^    \}(?=\n|$)",
        source,
    )
    writers = [block for block in recipe_blocks if "validExpertRecipeRequest(request.resource.data, uid)" in block]
    require(len(writers) == 1, "Expected one actual ordinary recipe slot writer")
    recipe = writers[0]
    creates = list(re.finditer(r"(?ms)^      allow create: if\s+.*?;$", recipe))
    require(len(creates) == 1, "Expected one actual recipe slot creator")
    create = creates[0].group()
    require("validExpertRecipeRequest(request.resource.data, uid)" in create, "Unsupported active recipe gate")
    if "nativeErasureOrdinaryWriteAllowed(uid)" not in create:
        start = "      allow create: if "
        tighter = create.replace(start, start + "nativeErasureOrdinaryWriteAllowed(uid)\n        && ", 1)
        old = recipe
        recipe = exactly_once(recipe, create, tighter, "existing recipe slot creator")
        source = exactly_once(source, old, recipe, "existing recipe slot writer match")

    tail = list(re.finditer(r"(?m)^    match /\{[^\n{}/]+\=\*\*\} \{[^\n]*$", source))
    require(len(tail) == 1, "Expected the active default catch-all match")
    combined = []
    for name in FRAGMENTS:
        fragment = read(base / name).strip() + "\n"
        for function in re.findall(r"(?m)^function (\w+)\(", fragment):
            require(not re.search(rf"(?m)^\s*function {re.escape(function)}\(", source),
                    f"Function already present: {function}; do not compose duplicate grants")
        combined.append(indent(fragment))
    pos = tail[0].start()
    result = source[:pos] + "\n".join(combined) + "\n" + source[pos:]
    require(top_block(result, fence_signature, "    ") == original_fence,
            "Existing writer attestation changed unexpectedly")
    # New guarded operations may reference the same attestation. Count them
    # separately instead of rejecting a safe extra use or losing the original.
    extra_guard = ("get(nativeErasureFencePath(key)).data.writerFenceContract"
                   " == 'pointify-native-erasure-all-writers-v1'")
    require(sum(part.count("writerFenceContract") for part in combined) == 2
            and sum(part.count(extra_guard) for part in combined) == 2
            and result.count("writerFenceContract") == source.count("writerFenceContract") + 2,
            "Unexpected change to writer attestation references")
    return result.encode("utf-8")


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--active", type=Path, required=True)
    cli.add_argument("--output", type=Path, required=True)
    args = cli.parse_args()
    require(args.active.resolve() != args.output.resolve(), "Never overwrite active export")
    candidate = compose_preview(args.active.read_bytes())
    with args.output.open("xb") as f:
        f.write(candidate)
    print(f"Prepared source only: {len(candidate)} bytes SHA-256 {sha256(candidate).hexdigest()}")


if __name__ == "__main__":
    main()
