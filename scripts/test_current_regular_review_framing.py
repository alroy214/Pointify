import io
import json
import socket
import ssl
import unittest
from contextlib import redirect_stdout
from unittest.mock import patch

import current_regular_review_framing as framing
import stage_typed_regular_candidate as client

BODY = b'{"status":"recorded"}'


def wire(body, fields=(), status=b'200 OK'):
    return (b'HTTP/1.1 ' + status + b'\r\nContent-Type: application/json\r\n'
            + b''.join(k+b': '+v+b'\r\n' for k,v in fields)+b'\r\n'+body)


def fixed(body):
    return wire(body, [(b'Content-Length', str(len(body)).encode())])


def chunked(parts, tail=b'0\r\n\r\n', fields=()):
    return wire(b''.join(format(len(p),'x').encode()+b'\r\n'+p+b'\r\n' for p in parts)+tail,
                [(b'Transfer-Encoding', b'chunked'), *fields])


class ReviewFramingTest(unittest.TestCase):
    def test_positive(self):
        for frame in [fixed(BODY), chunked([BODY]), chunked([BODY[:5],BODY[5:]]),
                chunked([BODY], tail=b'0\r\nX-Trace: test\r\n\r\n', fields=[(b'Trailer',b'X-Trace')])]:
            self.assertEqual(framing.parse_complete_review_response(frame), BODY)
        self.assertEqual(json.loads(framing.parse_complete_review_response(
            chunked([b'{"status":"review_created","number":1}']))), {'status':'review_created','number':1})

    def test_negative(self):
        length=(b'Content-Length',b'21'); te=(b'Transfer-Encoding',b'chunked')
        bad=[chunked([BODY],tail=t) for t in (b'0',b'0\r\n',b'0\r\n\r',b'0\r\nX-Trace: x',
             b'0\r\nX-Trace: x\r\n',b'0\r\n\r\nextra',b'0\r\nContent-Length: 0\r\n\r\n',
             b'0\r\nX-Trace: a\r\nX-Trace: b\r\n\r\n')]
        bad += [wire(BODY,[length,length]),wire(BODY,[length,te]),chunked([BODY],fields=[te]),
            wire(BODY,[(b'Transfer-Encoding',b'gzip, chunked')]),wire(BODY,[length,(b'Content-Encoding',b'gzip')]),
            wire(BODY,[length,(b'Content-Type',b'application/json')]),wire(BODY),wire(BODY,[length],b'302 Found'),
            fixed(BODY)+b'x',fixed(BODY)[:-1],fixed(b'x'*257),chunked([b'x'*257]),chunked([b'x']*129),
            wire(b'1;ext=yes\r\nx\r\n0\r\n\r\n',[te]),wire(b'1\r\nxX\r\n0\r\n\r\n',[te]),
            chunked([BODY],fields=[(b'Trailer',b'X-Trace')]),
            chunked([BODY],tail=b'0\r\nX-Other: x\r\n\r\n',fields=[(b'Trailer',b'X-Trace')]),b'x'*16385]
        for n,frame in enumerate(bad):
            with self.subTest(n=n),self.assertRaises(ValueError):
                framing.parse_complete_review_response(frame)

    def test_tls_one_send_and_exact_headers(self):
        events=[]; data=io.BytesIO(chunked([BODY]))
        class Raw:
            def __enter__(self): return self
            def __exit__(self,*a): pass
            def settimeout(self,n): self.timeout=n
            def connect(self,a): events.append(('connect',a))
        class TLS(Raw):
            def sendall(self,p): events.append(('send',p))
            def recv(self,n):
                value=data.read(min(n,7))
                if not value: raise TimeoutError('keepalive after complete frame')
                return value
        class Context:
            check_hostname=True; verify_mode=ssl.CERT_REQUIRED
            def wrap_socket(self,raw,server_hostname,suppress_ragged_eofs):
                events.append(('tls',server_hostname,suppress_ragged_eofs)); return TLS()
        with patch.object(framing.socket,'getaddrinfo',return_value=[(socket.AF_INET,socket.SOCK_STREAM,0,'',('192.0.2.1',443))]), \
                patch.object(framing.socket,'socket',return_value=Raw()), \
                patch.object(framing.ssl,'create_default_context',return_value=Context()):
            self.assertEqual(framing.post_current_review_raw('valid.fixture.token',b'{}'), BODY)
        self.assertEqual(len([e for e in events if e[0]=='send']),1)
        self.assertEqual(events[1],('tls',framing.HOST,False))
        self.assertIn(b'POST /api/expert/v2/gallery/current-regular-review HTTP/1.1\r\nHost: pointify-expert-preview-backup.onrender.com\r\n',events[2][1])
        self.assertIn(b'Authorization: Bearer valid.fixture.token\r\n',events[2][1])
        self.assertIn(b'Connection: close\r\n',events[2][1])

    def test_reject_bad_request_and_deadline(self):
        with patch.object(framing.socket,'getaddrinfo') as dns:
            with self.assertRaises(ValueError):
                framing.post_current_review_raw('bad\r\nHeader: yes',b'{}')
            with patch.object(framing,'monotonic',return_value=10),self.assertRaises(TimeoutError):
                framing._remaining(9)
            dns.assert_not_called()

    def test_default_client_exact_decoding_and_redaction(self):
        for body, expected in ((BODY, {'status':'recorded'}),
                (b'{"status":"review_created","number":11}', {'status':'review_created','number':11})):
            with patch.object(client,'post_current_review_raw',return_value=body) as post:
                self.assertEqual(client._post_current_review('valid.fixture.token',b'{}',None),expected)
                post.assert_called_once_with('valid.fixture.token',b'{}')
        with patch.object(client,'post_current_review_raw',return_value=b'{"status":"recorded","status":"recorded"}') as post:
            with redirect_stdout(io.StringIO()) as out,self.assertRaises(client.Unavailable):
                client._post_current_review('valid.fixture.token',b'{}',None)
            self.assertEqual(out.getvalue(),'Pointify review response rejected (json).\n')
            post.assert_called_once()
        with patch.object(client,'post_current_review_raw',side_effect=ValueError('sensitive raw response')) as post:
            with redirect_stdout(io.StringIO()) as out,self.assertRaises(client.Unavailable):
                client._post_current_review('valid.fixture.token',b'{}',None)
            self.assertEqual(out.getvalue(),'Pointify review response rejected (transport).\n')
            post.assert_called_once()


if __name__ == '__main__':
    unittest.main()
