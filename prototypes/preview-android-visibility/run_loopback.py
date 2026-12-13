"""Run the Android gateway through the exact unmounted #168 WSGI and a disposable demo DB."""
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from threading import Thread
from wsgiref.simple_server import WSGIRequestHandler, make_server

# Exact Pointify PR #168 c911fc274322a6ff733e3fd84064f42ed68b4756.
PINNED = {
    "account_visibility_transport.py": "ae28630fd1796fecca6a09bb08293076245a3b06bffc3de514ac5c947f689be4",
    "vector_account_visibility.py": "04ebf5d0ebb13be406ef5fffbcd798a17765012365a8998f6c7664f7cbdeca3e",
    "test_account_visibility_transport_emulator.py":
        "8d67543dee57e07a00d3e8db639eb1406f7c0cc559ec2d133d28a9114b0412c6",
}


class Quiet(WSGIRequestHandler):
    def log_message(self, *_args):
        return None


def main():
    if not re.fullmatch(r"127\.0\.0\.1:[1-9][0-9]{1,4}", os.getenv("FIRESTORE_EMULATOR_HOST", "")):
        raise SystemExit("Requires a disposable Firestore emulator on IPv4 loopback")
    backend = Path(sys.argv[1]).resolve()
    for name, digest in PINNED.items():
        if sha256((backend / name).read_bytes()).hexdigest() != digest:
            raise SystemExit(f"Backend contract bytes do not match #168: {name}")
    sys.path.insert(0, str(backend.parent))
    sys.path.insert(0, str(backend))
    from test_account_visibility_transport_emulator import VisibilityTransportEmulatorTest
    fixture = VisibilityTransportEmulatorTest("test_review_hide_restore_actual_owner_markers_and_exact_revision")
    fixture.setUp()
    requests = []

    def audit(env, start):
        if env["REQUEST_METHOD"] == "POST":
            length = int(env.get("CONTENT_LENGTH", "0"))
            if length > 128:
                raise ValueError("unbounded fixture request")
            body = env["wsgi.input"].read(length)
            # Keep the real handler authoritative; replay the exact original bytes.
            from io import BytesIO
            env["wsgi.input"] = BytesIO(body)
            keys = set(json.loads(body))
            assert keys == {"hidden", "expectedRevision"}
            assert not any(secret.encode() in body for secret in (fixture.a, fixture.b, "owner-a", "proof-a"))
            requests.append(body.decode("ascii"))
        return fixture.app(env, start)

    with make_server("127.0.0.1", 0, audit, handler_class=Quiet) as server:
        thread = Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            subprocess.run([*sys.argv[2:], str(server.server_port)], check=True, timeout=30)
        finally:
            server.shutdown()
            thread.join(timeout=2)
    assert requests == [
        '{"hidden":true,"expectedRevision":"0"}',
        '{"hidden":false,"expectedRevision":"1"}',
        '{"hidden":false,"expectedRevision":"1"}',
    ], requests
    assert fixture.get(fixture.a_design)["status"] == "published"
    assert fixture.get(fixture.b_design)["status"] == "published"
    assert fixture.get(fixture.backup) == {"fixture": "intact"}
    print("Pinned #168 accepted exact Android wire, rejected stale revision, preserved neighbor and backup")


if __name__ == "__main__":
    main()
