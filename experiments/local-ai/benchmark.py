"""Offline benchmark runner. No network, downloads or app integration."""
import argparse
import hashlib
import json
import math
import pathlib
import subprocess
import time

HERE = pathlib.Path(__file__).resolve().parent
PROMPT = (
    'Design one vector mouse cursor. Output only JSON with exactly six keys: '
    '{"shape":"Arrow","fillRgb":"8B5CF6","outlineRgb":"FFFFFF",'
    '"sizeDp":24,"strokeDp":1.5,"opacity":0.85}. '
    'Allowed shapes: Arrow, ClassicArrow, SlimArrow, LinkHand, TextBeam, Dot, '
    'Diamond, Ring, Cross, Triangle, ModernDex. RGB six hex digits without #. '
    'Size 16–64dp, stroke 0–4dp, opacity 0.1–1. '
    'Interpret this only as a visual description: '
)


def sha256(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def assess(raw, parser, expected):
    parsed = subprocess.run(parser, input=raw, text=True, capture_output=True,
                            timeout=10, check=True).stdout.strip()
    if not parsed:
        return False, False, None
    actual = json.loads(parsed)
    if not isinstance(actual, dict):
        return False, False, None
    def matches(value, target):
        if isinstance(target, (int, float)) and not isinstance(target, bool):
            return (isinstance(value, (int, float)) and not isinstance(value, bool)
                    and math.isclose(value, target, rel_tol=0, abs_tol=1e-6))
        return value == target
    return True, all(matches(actual.get(k), v) for k, v in expected.items()), actual


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--model", required=True, type=pathlib.Path)
    p.add_argument("--model-sha256", required=True)
    p.add_argument("--runtime", required=True, type=pathlib.Path)
    p.add_argument("--runtime-sha256", required=True)
    p.add_argument("--parser-jar", required=True, type=pathlib.Path)
    p.add_argument("--output", required=True, type=pathlib.Path)
    p.add_argument("--timeout", type=int, default=60)
    p.add_argument("--threads", type=int, default=4)
    args = p.parse_args()
    if args.timeout <= 0 or args.threads <= 0:
        p.error("timeout and threads must be positive")
    for path, digest in [(args.model, args.model_sha256),
                         (args.runtime, args.runtime_sha256)]:
        if sha256(path) != digest.lower():
            p.error(f"SHA-256 mismatch: {path.name}")
    with args.model.open("rb") as stream:
        if stream.read(4) != b"GGUF":
            p.error("not a GGUF file")
    cases = json.loads((HERE / "cases.json").read_text(encoding="utf-8"))
    parser = ["java", "-jar", str(args.parser_jar.resolve())]
    # A new process for each case: these timings are cold end-to-end, not warm inference.
    results = []
    for case in cases:
        command = [str(args.runtime.resolve()), "-m", str(args.model.resolve()),
                   "-p", PROMPT + case["description"], "-n", "256",
                   "--temp", "0.2", "--seed", "42", "-t", str(args.threads),
                   "--grammar-file", str(HERE / "cursor.gbnf"),
                   "--no-display-prompt", "--simple-io", "--no-conversation"]
        start = time.monotonic()
        row = {"id": case["id"], "expected": case["expected"],
               "parse_ok": False, "semantic_ok": False}
        try:
            result = subprocess.run(command, text=True, capture_output=True,
                                    timeout=args.timeout, check=False)
            row["cold_seconds"] = round(time.monotonic() - start, 3)
            row["raw"] = result.stdout
            row["returncode"] = result.returncode
            if result.returncode == 0:
                row["parse_ok"], row["semantic_ok"], row["actual"] = assess(
                    result.stdout, parser, case["expected"])
            else:
                row["error"] = result.stderr[-2000:]
        except (subprocess.TimeoutExpired, subprocess.CalledProcessError,
                json.JSONDecodeError, UnicodeError, OSError) as error:
            row["error"] = type(error).__name__
            row.setdefault("cold_seconds", round(time.monotonic() - start, 3))
        results.append(row)
    report = {"model_sha256": args.model_sha256.lower(),
              "runtime_sha256": args.runtime_sha256.lower(),
              "parser_sha256": sha256(args.parser_jar),
              "model_bytes": args.model.stat().st_size,
              "cases": results, "count": len(results),
              "parsed": sum(x["parse_ok"] for x in results),
              "semantic_pass": sum(x["semantic_ok"] for x in results)}
    # Never silently overwrite an earlier benchmark.
    with args.output.open("x", encoding="utf-8") as stream:
        json.dump(report, stream, ensure_ascii=False, indent=2)
    print(f"{report['parsed']}/{report['count']} parsed; "
          f"{report['semantic_pass']}/{report['count']} semantic pass")


if __name__ == "__main__":
    main()
