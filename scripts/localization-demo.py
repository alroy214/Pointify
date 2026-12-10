#!/usr/bin/env python3
"""Export and check a non-shipping Pointify localization demo."""
import argparse
import importlib.util
from pathlib import Path
import sys
import unicodedata
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
SPEC = importlib.util.spec_from_file_location("localization_gate", Path(__file__).with_name("check-localization.py"))
gate = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(gate)

LOCALES = {"he": "values-iw", "es": "values-es"}
RTL_STRONG = {"R", "AL"}
BIDI_OVERRIDES = {"LRE", "RLE", "LRO", "RLO", "PDF"}


def demo_directory(root, locale):
    return root / "docs" / "localization-examples" / LOCALES[locale]


def bidi_errors(xml, locale):
    """Sanity-check demo text; this does not test rendered RTL layouts."""
    errors = []
    for resource in ET.fromstring(xml):
        if resource.tag == "string":
            items = [resource]
        elif resource.tag in {"plurals", "string-array"}:
            items = list(resource)
        else:
            continue
        for item in items:
            directions = {unicodedata.bidirectional(ch) for ch in "".join(item.itertext())}
            name = resource.get("name")
            if item.get("quantity"):
                name = f"{name}/{item.get('quantity')}"
            if directions & BIDI_OVERRIDES:
                errors.append(f"{name}: remove explicit directional overrides or embeddings")
            if locale == "he" and not directions & RTL_STRONG:
                errors.append(f"{name}: expected actual RTL text")
    return errors


def validate(root, locale, directory=None):
    sample = demo_directory(root, locale)
    candidate = sample if directory is None else directory
    xml = candidate / "strings.xml"
    if sorted(candidate.glob("*.xml")) != [xml]:
        raise ValueError("Use a demo directory containing exactly one strings.xml.")
    english = gate.load(root / "app" / "src" / "main" / "res" / "values")
    expected_names = gate.load(sample)
    if not expected_names:
        raise ValueError("The tracked demo must contain translatable resources.")
    # Validate a deliberate subset. Never use this as a full app translation gate.
    expected = {name: english[name] for name in expected_names}
    errors = gate.compare(expected, gate.load(candidate))
    payload = xml.read_text(encoding="utf-8")
    return payload, errors + bidi_errors(payload, locale)


def main(argv=None, root=ROOT):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("locale", choices=LOCALES)
    parser.add_argument("--directory", type=Path, help="check a contributor's demo directory instead")
    parser.add_argument("--check", action="store_true", help="verify without printing the XML")
    args = parser.parse_args(argv)
    try:
        xml, errors = validate(root, args.locale, args.directory)
    except (OSError, ET.ParseError, ValueError, KeyError) as error:
        print(f"Localization demo failed: {error}", file=sys.stderr)
        return 1
    for error in errors:
        print(error, file=sys.stderr)
    if errors:
        return 1
    if not args.check:
        sys.stdout.write(xml)
    return 0


if __name__ == "__main__":
    sys.exit(main())
