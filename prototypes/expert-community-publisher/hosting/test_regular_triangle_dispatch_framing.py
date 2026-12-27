"""Real stdlib HTTPResponse byte fixtures; no sockets, API calls or secrets."""
from http.client import HTTPResponse
from io import BytesIO
import json
import unittest

import regular_triangle_dispatch_framing as framing
import regular_triangle_dispatch_receipt as dispatch
import test_regular_triangle_continuation_contract as base


class RawSocket:
    def __init__(self, data):
        self.data = data

    def makefile(self, mode):
        assert mode == "rb"
        return BytesIO(self.data)


def wire(body, fields=(), *, status=b"200 OK"):
    return (b"HTTP/1.1 " + status + b"\r\nContent-Type: application/json\r\n"
            + b"".join(name + b": " + value + b"\r\n" for name, value in fields)
            + b"\r\n" + body)


def fixed(body):
    return wire(body, [(b"Content-Length", str(len(body)).encode("ascii"))])


def chunks(parts, *, tail=b"0\r\n\r\n"):
    return b"".join(format(len(p), "x").encode("ascii") + b"\r\n" + p + b"\r\n" for p in parts) + tail


def chunked(parts, *, tail=b"0\r\n\r\n", fields=()):
    return wire(chunks(parts, tail=tail), [(b"Transfer-Encoding", b"chunked"), *fields])


def stdlib_body(data):
    response = HTTPResponse(RawSocket(data))
    try:
        response.begin()
        return response.read(framing.MAX_BODY + 1)
    finally:
        response.close()


class StrictRawReceiptFramingTest(base.TriangleContinuationContractTest):
    def setUp(self):
        super().setUp()
        run = self.run.run_id
        self.value = {"workflow_run_id": int(run),
            "run_url": dispatch.sender.API + "/repos/" + dispatch.sender.REPOSITORY + "/actions/runs/" + run,
            "html_url": "https://github.com/" + dispatch.sender.REPOSITORY + "/actions/runs/" + run}
        self.body = json.dumps(self.value).encode("ascii")

    def raw_binding(self, data, *, clean_eof=False, url=None):
        return dispatch._receipt_from_complete_wire(data, self.raw,
            received_url=dispatch.sender.DISPATCH if url is None else url, clean_eof=clean_eof)

    def test_strict_real_httpresponse_valid_fixed_and_chunked(self):
        first, last = self.body[:13], self.body[13:]
        payloads = [fixed(self.body), chunked([first, last]), chunked([self.body],
            tail=b"0\r\nX-Trace: fixture\r\n\r\n", fields=[(b"Trailer", b"X-Trace")])]
        binding = self.raw_binding(payloads[0])
        for frame in payloads:
            with self.subTest(frame_size=len(frame)):
                self.assertEqual(stdlib_body(frame), self.body)
                self.assertEqual(framing.parse_complete_http_response(frame), self.body)
                self.assertEqual(self.raw_binding(frame), binding)
        self.assertEqual(binding.identity, self.run)
        self.assertNotIn(self.companion, self.db.rows)
        self.check_original()

    def test_stdlib_ambiguous_trailer_eof_is_never_raw_complete(self):
        # Real CPython HTTPResponse returns the exact body even though these
        # final frames lack a required terminal empty line (and second lacks
        # the final CRLF of the trailer itself).
        for tail in (b"0\r\n", b"0\r\nX-Trace: broken"):
            frame = chunked([self.body], tail=tail)
            self.assertEqual(stdlib_body(frame), self.body)
            with self.assertRaises(ValueError):
                self.raw_binding(frame)

    def test_strict_chunk_rejections(self):
        payload = self.body
        bad = [chunked([payload], tail=b"0"), chunked([payload], tail=b"0\r\n\r"),
            chunked([payload], tail=b"0\r\nX-Trace: x\r\n"),
            chunked([payload], tail=b"0\r\n\r\nextra"),
            chunked([payload], tail=b"0\r\nContent-Length: 0\r\n\r\n"),
            chunked([payload], tail=b"0\r\nX-Trace: a\r\nX-Trace: b\r\n\r\n"),
            chunked([payload], fields=[(b"Trailer", b"X-Trace")]),
            chunked([payload], tail=b"0\r\nX-Other: fixture\r\n\r\n", fields=[(b"Trailer", b"X-Trace")]),
            wire(b"1\r\naX\r\n0\r\n\r\n", [(b"Transfer-Encoding", b"chunked")]),
            wire(b"x\r\na\r\n0\r\n\r\n", [(b"Transfer-Encoding", b"chunked")]),
            wire(b"1;foo=bar\r\na\r\n0\r\n\r\n", [(b"Transfer-Encoding", b"chunked")]),
            chunked([b"x" * (framing.MAX_BODY + 1)]),
            chunked([b"a"] * (framing.MAX_CHUNKS + 1))]
        for index, frame in enumerate(bad):
            with self.subTest(index=index), self.assertRaises(ValueError):
                framing.parse_complete_http_response(frame)

    def test_rejects_ambiguous_headers_long_or_invalid_response(self):
        payload = self.body
        length = (b"Content-Length", str(len(payload)).encode("ascii"))
        te = (b"Transfer-Encoding", b"chunked")
        bad = [wire(payload, [length, length]), wire(chunks([payload]), [te, te]),
            wire(chunks([payload]), [length, te]), wire(payload, [(b"Transfer-Encoding", b"gzip, chunked")]),
            wire(payload, [length, (b"Content-Encoding", b"gzip")]),
            wire(payload, [length, (b"Content-Type", b"application/json")]),
            wire(payload+b"x", [length]), wire(payload[:-1], [length]),
            wire(payload, [length], status=b"302 Found"), wire(payload, [length], status=b"204 No Content"),
            fixed(b"x" * (framing.MAX_BODY + 1)), b"x" * (framing.MAX_FRAME + 1),
            fixed(payload).replace(b"\r\n", b"\n"),
            fixed(payload).replace(b"Content-Type:", b" Content-Type:"),
            fixed(payload).replace(b"application/json", b"text/html"),
            wire(payload, [length, (b"X-Test", b"x" * framing.MAX_HEADER)])]
        for i, frame in enumerate(bad):
            with self.subTest(i=i), self.assertRaises(ValueError):
                framing.parse_complete_http_response(frame, clean_eof=True)

    def test_eof_requires_trusted_clean_close_and_semantics(self):
        frame = wire(self.body, [(b"Connection", b"close")])
        self.assertEqual(stdlib_body(frame), self.body)
        with self.assertRaises(ValueError):
            self.raw_binding(frame)
        self.assertEqual(self.raw_binding(frame, clean_eof=True), self.raw_binding(fixed(self.body)))
        for bad in (wire(self.body), wire(self.body, [(b"Connection", b"keep-alive")]),
                    wire(self.body, [(b"Connection", b"close"), (b"Connection", b"close")]),
                    wire(b"x" * (framing.MAX_BODY + 1), [(b"Connection", b"close")])):
            with self.assertRaises(ValueError):
                framing.parse_complete_http_response(bad, clean_eof=True)
        with self.assertRaises(ValueError):
            self.raw_binding(fixed(self.body), url="https://example.invalid")
        for value in (self.value | {"workflow_run_id": True}, self.value | {"html_url": "https://example.invalid"}):
            with self.assertRaises(ValueError):
                self.raw_binding(chunked([json.dumps(value).encode()]))
        with self.assertRaises(ValueError):
            self.raw_binding(chunked([b'{"workflow_run_id":1,"workflow_run_id":2}']))
        self.assertNotIn(self.companion, self.db.rows)
        self.check_original()


if __name__ == "__main__":
    unittest.main()
