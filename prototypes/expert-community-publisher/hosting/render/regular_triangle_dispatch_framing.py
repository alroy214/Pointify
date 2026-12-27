"""Pure bounded HTTP/1.1 dispatch receipt framing; no HTTP client or network.

Stock http.client decoding cannot establish final zero-chunk/trailer CRLF
completeness. This parser consumes complete raw bytes from a future separately
reviewed fixed-endpoint TLS transport. It is never mounted or invoked live.
A clean EOF assertion is trusted internal transport evidence only; it must
mean authenticated TLS close_notify, not timeout or a ragged socket close.
"""
import re

MAX_BODY = 2048
MAX_HEADER = 8192
MAX_FRAME = 16384
MAX_CHUNKS = 128
MAX_TRAILERS = 16
MAX_TRAILER_BYTES = 2048
_TOKEN = rb"[!#$%&'*+.^_`|~0-9A-Za-z-]+"
_FORBIDDEN_TRAILERS = frozenset((b"content-length", b"transfer-encoding", b"content-encoding",
    b"content-type", b"trailer", b"connection", b"host", b"authorization", b"location"))


def _need(condition):
    if not condition:
        raise ValueError("triangle-dispatch-framing-unavailable")


def _field(line):
    name, sep, value = line.partition(b":")
    _need(sep == b":" and re.fullmatch(_TOKEN, name) is not None
          and re.fullmatch(rb"[\t -~]*", value) is not None)
    return name.lower(), value.strip(b" \t")


def _single(fields, name):
    values = fields.get(name, [])
    _need(len(values) <= 1)
    return values[0] if values else None


def _line(data, offset, limit):
    end = data.find(b"\r\n", offset, min(len(data), offset + limit + 2))
    _need(end >= offset and end - offset <= limit)
    return data[offset:end], end + 2


def _chunked(data, declared):
    chunks, offset, total = [], 0, 0
    for _ in range(MAX_CHUNKS + 1):
        line, offset = _line(data, offset, 8)
        # Deliberately narrow: no chunk extensions or unsupported syntax.
        _need(re.fullmatch(rb"[0-9a-fA-F]{1,8}", line) is not None)
        count = int(line, 16)
        if count == 0:
            break
        total += count
        _need(total <= MAX_BODY and offset + count + 2 <= len(data))
        chunks.append(data[offset:offset + count])
        offset += count
        _need(data[offset:offset + 2] == b"\r\n")
        offset += 2
    else:
        _need(False)
    _need(len(chunks) <= MAX_CHUNKS and total > 0)
    trailer_start, names = offset, set()
    for _ in range(MAX_TRAILERS + 1):
        line, offset = _line(data, offset, 1024)
        _need(offset - trailer_start <= MAX_TRAILER_BYTES)
        if not line:
            break
        name, _ = _field(line)
        _need(name not in _FORBIDDEN_TRAILERS and name not in names)
        names.add(name)
    else:
        _need(False)
    _need(len(names) <= MAX_TRAILERS and offset == len(data))
    if declared is not None:
        _need(names == declared)
    return b"".join(chunks)


def parse_complete_http_response(data, *, clean_eof=False):
    """Accept one exact 200 JSON body, framing only; semantic validation follows.

    The future socket reader must enforce MAX_FRAME+1 and an absolute deadline
    before it can call this function. No ambiguous/extra/truncated wire is valid.
    Fixed-length and chunked framing do not rely on a claimed clean EOF.
    """
    _need(type(data) is bytes and 0 < len(data) <= MAX_FRAME and type(clean_eof) is bool)
    end = data.find(b"\r\n\r\n", 0, MAX_HEADER + 4)
    _need(end > 0 and end + 4 <= MAX_HEADER)
    lines, body = data[:end].split(b"\r\n"), data[end + 4:]
    _need(len(lines) <= 65 and re.fullmatch(rb"HTTP/1\.1 200(?: [ -~]{0,100})?", lines[0]) is not None)
    fields = {}
    for line in lines[1:]:
        name, value = _field(line)
        fields.setdefault(name, []).append(value)
    content_type = _single(fields, b"content-type")
    _need(content_type is not None and content_type.lower() in
          (b"application/json", b"application/json; charset=utf-8")
          and b"content-encoding" not in fields)
    length, transfer = _single(fields, b"content-length"), _single(fields, b"transfer-encoding")
    trailer = _single(fields, b"trailer")
    connection = _single(fields, b"connection")
    _need(length is None or transfer is None)
    if length is not None:
        _need(trailer is None and re.fullmatch(rb"[1-9][0-9]{0,3}", length) is not None
              and len(body) == int(length) <= MAX_BODY)
        return body
    if transfer is not None:
        _need(transfer.lower() == b"chunked")
        declared = None
        if trailer is not None:
            values = [v.strip(b" \t").lower() for v in trailer.split(b",")]
            _need(0 < len(values) <= MAX_TRAILERS and all(re.fullmatch(_TOKEN, v) is not None
                  and v not in _FORBIDDEN_TRAILERS for v in values) and len(set(values)) == len(values))
            declared = set(values)
        return _chunked(body, declared)
    # A close-delimited response is not valid merely because socket.read ended.
    _need(trailer is None and clean_eof is True and connection is not None
          and connection.lower() == b"close" and 0 < len(body) <= MAX_BODY)
    return body
