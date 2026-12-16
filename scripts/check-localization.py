#!/usr/bin/env python3
"""Check Pointify's Android text resources and declared language status."""
import argparse
import json
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
TEXT_TYPES = {"string", "plurals", "string-array"}
QUANTITIES = {"zero", "one", "two", "few", "many", "other"}
LOCALE = re.compile(r"^values-(?:[a-z]{2,3}(?:-r[A-Z]{2})?|b\+[^-]+)(?:-|$)")
# Android/Java Formatter syntax. Require explicit indexes for argument tokens.
FORMAT = re.compile(r"%(?:(?P<index>[1-9]\d*)\$)?[-#+ 0,(]*\d*(?:\.\d+)?(?P<type>[tT][a-zA-Z]|[bBhHsScCdoxXeEfgGaA%n])")


def signature(node, formatted=True):
    """Return argument index/type pairs; %% and %n are not arguments."""
    if not formatted:
        return frozenset()
    text = "".join(node.itertext())
    args = set()
    invalid = []
    pos = 0
    while (start := text.find("%", pos)) != -1:
        match = FORMAT.match(text, start)
        if not match:
            invalid.append(start)
            pos = start + 1
            continue
        pos = match.end()
        kind = match["type"]
        if kind in {"%", "n"}:
            continue
        if not match["index"]:
            raise ValueError("format argument must use a positional index")
        args.add((int(match["index"]), kind))
    if args and invalid:
        raise ValueError("invalid percent escape in formatted text")
    return frozenset(args)


def load(directory):
    resources = {}
    for path in sorted(directory.glob("*.xml")):
        root = ET.parse(path).getroot()
        if root.tag != "resources":
            raise ValueError(f"{path}: expected resources root")
        for node in root:
            if node.tag not in TEXT_TYPES:
                continue
            name = node.get("name")
            if not name or name in resources:
                raise ValueError(f"{path}: missing or duplicate text resource {name}")
            formatted = node.get("formatted") != "false"
            translatable = node.get("translatable") != "false"
            if node.tag == "string":
                items = {"string": signature(node, formatted)}
            elif node.tag == "plurals":
                items = {}
                for item in node:
                    quantity = item.get("quantity")
                    if item.tag != "item" or quantity not in QUANTITIES or quantity in items:
                        raise ValueError(f"{path}: {name}: invalid or duplicate plural quantity")
                    items[quantity] = signature(item, formatted)
                if "other" not in items:
                    raise ValueError(f"{path}: {name}: missing plural 'other'")
            else:
                if any(item.tag != "item" for item in node):
                    raise ValueError(f"{path}: {name}: invalid string-array item")
                items = {str(i): signature(item, formatted) for i, item in enumerate(node)}
            resources[name] = (node.tag, translatable, formatted, items)
    return resources


def compare(source, translated):
    errors = []
    expected = {name for name, entry in source.items() if entry[1]}
    errors.extend(f"missing resource: {name}" for name in sorted(expected - translated.keys()))
    errors.extend(f"unknown or non-translatable resource: {name}" for name in sorted(translated.keys() - expected))
    for name in sorted(expected & translated.keys()):
        kind, _, formatted, original = source[name]
        actual_kind, translatable, actual_formatted, actual = translated[name]
        if kind != actual_kind or formatted != actual_formatted or not translatable:
            errors.append(f"{name}: resource type or formatting attributes differ")
            continue
        if kind == "string-array" and original.keys() != actual.keys():
            errors.append(f"{name}: string-array length differs")
            continue
        for item, args in actual.items():
            reference = original.get(item, original.get("other"))
            if args != reference:
                errors.append(f"{name}/{item}: format argument indexes/types differ")
    return errors


def check(root, allow_ai_drafts=False):
    config = json.loads((root / "docs/localization-status.json").read_text(encoding="utf-8"))
    errors = []
    for module, settings in config.items():
        directory = (root / settings.get("res", f"{module}/src/main/res")).resolve()
        if not directory.is_relative_to(root.resolve()):
            raise ValueError(f"{module}: resource path must stay inside the repository")
        source = load(directory / "values")
        if not source:
            errors.append(f"{module}: source strings missing")
        declared = settings["locales"]
        found = {
            path.name for path in directory.glob("values-*")
            if path.is_dir() and LOCALE.match(path.name) and load(path)
        }
        errors.extend(f"{module}/{name}: locale not declared" for name in sorted(found - declared.keys()))
        errors.extend(f"{module}/{name}: declared locale missing" for name in sorted(declared.keys() - found))
        for name in sorted(found & declared.keys()):
            status = declared[name]
            allowed = {"reviewed", "existing-review-pending"}
            if allow_ai_drafts:
                allowed.add("ai-generated-review-pending")
            if status not in allowed:
                errors.append(f"{module}/{name}: unsupported status; draft translations belong in PRs")
            errors.extend(f"{module}/{name}: {error}" for error in compare(source, load(directory / name)))
        print(f"{module}: {len(source)} source resources; {len(found)} existing locale directories")
    return errors


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--allow-ai-drafts", action="store_true",
                        help="Check complete AI proposals without marking them reviewed")
    options = parser.parse_args()
    try:
        errors = check(ROOT, allow_ai_drafts=options.allow_ai_drafts)
    except (OSError, ValueError, KeyError, ET.ParseError) as error:
        print(f"Localization validation failed: {error}", file=sys.stderr)
        return 1
    for error in errors:
        print(error, file=sys.stderr)
    if errors:
        return 1
    print("Localization resource checks passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
