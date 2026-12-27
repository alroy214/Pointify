"""Strict bounded HTTP/1.1 response framing for the fixed Regular review POST."""
import queue
import re
import socket
import ssl
import sys
from threading import Thread
from time import monotonic

HOST = "pointify-expert-preview-backup.onrender.com"
PATH = "/api/expert/v2/gallery/current-regular-review"
MAX_BODY, MAX_HEADER, MAX_FRAME = 256, 8192, 16384
MAX_CHUNKS, MAX_TRAILERS, MAX_TRAILER_BYTES = 128, 16, 2048
_TOKEN = rb"[!#$%&'*+.^_`|~0-9A-Za-z-]+"
_FORBIDDEN_TRAILERS = frozenset((b"content-length", b"transfer-encoding", b"content-encoding",
    b"content-type", b"trailer", b"connection", b"host", b"authorization", b"location"))


def _require(ok):
    if not ok:
        raise ValueError("regular-review-framing-unavailable")


def _field(line):
    name, sep, value = line.partition(b":")
    _require(sep == b":" and re.fullmatch(_TOKEN, name) is not None
             and re.fullmatch(rb"[\t -~]*", value) is not None)
    return name.lower(), value.strip(b" \t")


def _single(fields, name):
    values = fields.get(name, [])
    _require(len(values) <= 1)
    return values[0] if values else None


def _line(data, offset, limit):
    end = data.find(b"\r\n", offset, min(len(data), offset + limit + 2))
    _require(end >= offset and end - offset <= limit)
    return data[offset:end], end + 2


def _chunked(data, declared):
    chunks, offset, total = [], 0, 0
    for _ in range(MAX_CHUNKS + 1):
        line, offset = _line(data, offset, 8)
        _require(re.fullmatch(rb"[0-9a-fA-F]{1,8}", line) is not None)
        count = int(line, 16)
        if count == 0:
            break
        total += count
        _require(total <= MAX_BODY and offset + count + 2 <= len(data))
        chunks.append(data[offset:offset + count])
        offset += count
        _require(data[offset:offset + 2] == b"\r\n")
        offset += 2
    else:
        _require(False)
    _require(len(chunks) <= MAX_CHUNKS and total > 0)
    trailer_start, names = offset, set()
    for _ in range(MAX_TRAILERS + 1):
        line, offset = _line(data, offset, 1024)
        _require(offset - trailer_start <= MAX_TRAILER_BYTES)
        if not line:
            break
        name, _ = _field(line)
        _require(name not in _FORBIDDEN_TRAILERS and name not in names)
        names.add(name)
    else:
        _require(False)
    _require(len(names) <= MAX_TRAILERS and offset == len(data))
    if declared is not None:
        _require(names == declared)
    return b"".join(chunks)


def parse_complete_review_response(data):
    """Exactly one HTTP/1.1 200 JSON response with complete fixed or chunked framing."""
    _require(type(data) is bytes and 0 < len(data) <= MAX_FRAME)
    end = data.find(b"\r\n\r\n", 0, MAX_HEADER + 4)
    _require(end > 0 and end + 4 <= MAX_HEADER)
    lines, body = data[:end].split(b"\r\n"), data[end + 4:]
    _require(len(lines) <= 65 and re.fullmatch(rb"HTTP/1\.1 200(?: [ -~]{0,100})?", lines[0]) is not None)
    fields = {}
    for line in lines[1:]:
        name, value = _field(line)
        fields.setdefault(name, []).append(value)
    content_type = _single(fields, b"content-type")
    _require(content_type is not None and content_type.lower() in
             (b"application/json", b"application/json; charset=utf-8")
             and b"content-encoding" not in fields)
    length, transfer = _single(fields, b"content-length"), _single(fields, b"transfer-encoding")
    trailer = _single(fields, b"trailer")
    _single(fields, b"connection")
    _require((length is None) != (transfer is None))
    if length is not None:
        _require(trailer is None and re.fullmatch(rb"[1-9][0-9]{0,2}", length) is not None
                 and len(body) == int(length) <= MAX_BODY)
        return body
    _require(transfer.lower() == b"chunked")
    declared = None
    if trailer is not None:
        values = [v.strip(b" \t").lower() for v in trailer.split(b",")]
        _require(0 < len(values) <= MAX_TRAILERS and all(re.fullmatch(_TOKEN, v) is not None
                  and v not in _FORBIDDEN_TRAILERS for v in values) and len(set(values)) == len(values))
        declared = set(values)
    return _chunked(body, declared)


def _remaining(deadline):
    remaining = deadline - monotonic()
    if remaining <= 0:
        raise TimeoutError("regular-review-deadline")
    return remaining


def _resolve_one(deadline):
    """Bound resolver wait; the daemon does DNS only and never connects or sends."""
    result = queue.Queue(maxsize=1)
    def resolve():
        try:
            result.put(socket.getaddrinfo(HOST, 443, type=socket.SOCK_STREAM))
        except Exception:
            result.put(None)
    Thread(target=resolve, daemon=True).start()
    addresses = result.get(timeout=_remaining(deadline))
    _require(bool(addresses))
    return addresses[0]


def post_current_review_raw(token, body, *, timeout=240):
    """A single direct CA-verified TLS POST; no proxy, redirect, retry or auth changes."""
    _require(type(token) is str and re.fullmatch(r"[A-Za-z0-9_.-]{1,8192}", token) is not None
             and type(body) is bytes and 1 <= len(body) <= 1100 and timeout == 240)
    deadline = monotonic() + timeout
    # Match the normal urllib request headers, but retain actual response bytes.
    packet = ("POST " + PATH + " HTTP/1.1\r\nHost: " + HOST +
              "\r\nAuthorization: Bearer " + token + "\r\nContent-Type: application/json" +
              "\r\nAccept: application/json\r\nCache-Control: no-store\r\nAccept-Encoding: identity" +
              "\r\nConnection: close\r\nUser-Agent: Python-urllib/" +
              str(sys.version_info.major) + "." + str(sys.version_info.minor) +
              "\r\nContent-Length: " + str(len(body)) + "\r\n\r\n").encode("ascii") + body
    family, kind, proto, _, address = _resolve_one(deadline)
    context = ssl.create_default_context()
    _require(context.check_hostname and context.verify_mode == ssl.CERT_REQUIRED)
    with socket.socket(family, kind, proto) as raw:
        raw.settimeout(_remaining(deadline))
        raw.connect(address)
        raw.settimeout(_remaining(deadline))
        with context.wrap_socket(raw, server_hostname=HOST, suppress_ragged_eofs=False) as tls:
            tls.settimeout(_remaining(deadline))
            tls.sendall(packet)  # Exactly one request, no retry after uncertainty.
            frame = bytearray()
            while True:
                tls.settimeout(_remaining(deadline))
                data = tls.recv(min(4096, MAX_FRAME + 1 - len(frame)))
                # EOF never establishes framing. A complete message is proved
                # by its own declared length or final zero-chunk/trailer CRLF.
                _require(bool(data))
                frame.extend(data)
                _require(len(frame) <= MAX_FRAME)
                try:
                    result = parse_complete_review_response(bytes(frame))
                except ValueError:
                    # May be fragmented; wait only within the fixed cap/deadline.
                    continue
                _remaining(deadline)
                return result
