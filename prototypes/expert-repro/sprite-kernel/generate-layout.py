#!/usr/bin/env python3
"""Derive only fixed FP32 byte offsets from the exact original m-p1 ONNX."""
import hashlib
from pathlib import Path
import re
import sys

MODEL_SHA = "9463bbafc304d173488a736bfc1dac7c407883d8b792a5968fdb40637428e747"


def varint(data, offset):
    value = 0
    for shift in range(0, 64, 7):
        byte = data[offset]
        offset += 1
        value |= (byte & 127) << shift
        if byte < 128:
            return value, offset
    raise ValueError("Invalid protobuf varint")


def fields(data):
    offset = 0
    while offset < len(data):
        tag, offset = varint(data, offset)
        key, wire = divmod(tag, 8)
        if wire == 0:
            value, offset = varint(data, offset)
        elif wire == 2:
            count, offset = varint(data, offset)
            value = data[offset:offset + count]
            offset += count
        elif wire in (1, 5):
            count = 8 if wire == 1 else 4
            value = data[offset:offset + count]
            offset += count
        else:
            raise ValueError(f"Unexpected protobuf wire type {wire}")
        yield key, value


def values(message, key):
    return [value for field, value in fields(message) if field == key]


def model_offsets(data):
    assert hashlib.sha256(data).hexdigest() == MODEL_SHA
    graph = values(memoryview(data), 7)[0]
    tensors = {
        bytes(values(tensor, 8)[0]).decode(): bytes(values(tensor, 9)[0])
        for tensor in values(graph, 5)
    }
    layout = {key: raw for key, raw in tensors.items() if not key.startswith("onnx::")}
    for node in values(graph, 1):
        name = bytes(values(node, 3)[0]).decode()
        if re.fullmatch(r"/(text_proj|pix_in|pix_out|blocks\.\d+/(qkv|proj|fc1|fc2))/MatMul", name):
            weight_name = bytes(values(node, 1)[1]).decode()
            alias = name.strip("/").rsplit("/", 1)[0].replace("/", ".") + ".weight"
            layout[alias] = tensors[weight_name]
        elif name == "/Constant_12":
            attribute, = values(node, 5)
            tensor, = values(attribute, 5)
            raw, = values(tensor, 9)
            assert len(raw) == 256 * 192 * 4
            layout["pix_pos"] = bytes(raw)

    assert "pix_pos" in layout and len(layout) == 111
    for key, raw in sorted(layout.items()):
        offset = data.find(raw)
        assert offset >= 0 and len(raw) % 4 == 0
        label = re.sub(r"\W", "_", key)
        yield f"#define W_{label} {offset}"


if __name__ == "__main__":
    print("/* Generated offsets for the exact pinned official ONNX; no weights included. */")
    print("\n".join(model_offsets(Path(sys.argv[1]).read_bytes())))
