#!/usr/bin/env python3
"""Verify the pinned upstream and split tokenizer sources byte-for-byte, without compiling."""
import argparse
from hashlib import sha256
from pathlib import Path
import re
import subprocess

PIN = "1f843098c1f25f432846aa7e4fc11011b53ff51c"
DIR = Path("src/tokenizers/vocab")
UPSTREAM = "d52fff67f47e3eaf7123bc7f9b7800674001f1f7b7b47d8a3222b70eb19e7dad"
DECLARATIONS = "eb0d3eb4b1b9f266fed654881da9f6dcf45fce7e34319c153beb013c68b1de9d"
FUNCTIONS = {
    "clip_merges": ("clip_merges", "clip_merges_utf8_c_str", "e72503b7fa1727832b76ad50af8cbce38e0fbb25f0b8529b6b75895a87889b67"),
    "qwen2_merges": ("qwen_merges", "qwen2_merges_utf8_c_str", "9e82dcb50ea61914831cc41b90c23fb5294ea04a57e9b4f52b874ffd0738c785"),
    "mistral_merges": ("mistral_merges", "mistral_merges_utf8_c_str", "52f87b59ed62e9f1d1d555e08b08ffdd0e519217cf1137365444fdbba7f75276"),
    "mistral_vocab_json": ("mistral_vocab", "mistral_vocab_json_utf8_c_str", "702f57d2bca97449390115f2ff6f131ca63f6f6e6c769b22184090a54b650eea"),
    "t5_tokenizer_json": ("t5", "t5_tokenizer_json_str", "6623d1e0097f56b98e2582ac8e44b0cd20400f801c1f21853e69a2f0f87a0d9e"),
    "umt5_tokenizer_json": ("umt5", "umt5_tokenizer_json_str", "0271d894b8444569f18b0a676abd330931392a1d29585d3bcfae392a8c6c03fc"),
    "gemma_merges": ("gemma_merges", "gemma_merges_utf8_c_str", "1923956aae24534c14f1b2f90e9c6d2e79223ac81eab600d2459e153941cb724"),
    "gemma_vocab_json": ("gemma_vocab", "gemma_vocab_json_utf8_c_str", "468b2fba6c00e91ab92aecae02f319bb31925a5042c6a7fd3acbd2100214a7a2"),
}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def verify(upstream, patched):
    require(subprocess.check_output(["git", "-C", str(upstream), "rev-parse", "HEAD"], text=True).strip() == PIN,
            "Unexpected upstream revision")
    original = (upstream / DIR / "vocab.cpp").read_bytes()
    require(sha256(original).hexdigest() == UPSTREAM, "Unexpected combined vocabulary source")
    by_function = {m[1].decode(): m[0] for m in re.finditer(
        rb"std::string load_(\w+)\(\) \{\n.*?\n\}\n", original, re.S
    )}
    require(set(by_function) == set(FUNCTIONS), "Unexpected upstream function set")
    require(not (patched / DIR / "vocab.cpp").exists(), "Combined TU was not removed")
    require({p.name for p in (patched / DIR).glob("*.cpp")} ==
            {f"vocab_{name}.cpp" for name in FUNCTIONS}, "Unexpected split TU set")
    require(sha256((patched / DIR / "vocab.h").read_bytes()).hexdigest() == DECLARATIONS,
            "Vocabulary public declarations were changed")
    totals = {"upstream": 0, "largest_split": 0}
    aggregate = sha256()
    for name, (header, symbol, digest) in FUNCTIONS.items():
        data = (patched / DIR / f"{header}.hpp").read_bytes()
        require(sha256(data).hexdigest() == digest, f"Vocabulary header changed: {header}")
        expected = f'#include "vocab.h"\n#include "{header}.hpp"\n\n'.encode() + by_function[name]
        require((patched / DIR / f"vocab_{name}.cpp").read_bytes() == expected,
                f"Split function or include differs: {name}")
        require(by_function[name].count(symbol.encode()) == 2, f"Unexpected byte symbol for {name}")
        totals["upstream"] += len(data)
        totals["largest_split"] = max(totals["largest_split"], len(data))
        aggregate.update(f"{name}\n{header}\n{symbol}\n{digest}\n".encode())
    print(f"8 exact functions and headers; map SHA256 {aggregate.hexdigest()}; "
          f"{totals['upstream']} combined header bytes -> {totals['largest_split']} largest TU header")


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("upstream", type=Path)
    cli.add_argument("split", type=Path)
    args = cli.parse_args()
    verify(args.upstream, args.split)
