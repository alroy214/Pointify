"""Offline packaging layout fixture; synthetic assets are not production models."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[3]
STAGE = ROOT / "prototypes/expert-community-publisher/hosting/stage-preview.sh"
PINS = (
    "9463bbafc304d173488a736bfc1dac7c407883d8b792a5968fdb40637428e747  model.onnx\n"
    "a4568a00cc140e9b321f26a31bbed91dd15e9a664fa3f65b90e269d228456178  vocab.json\n"
    "c847f2c7a43df1354a77813c5dc68a2cefbcac211b0ac4159d7d91480a990650  palette.bin\n"
)


class CreatorGuestPackagingTest(unittest.TestCase):
    def test_actual_render_stage_copies_exact_module_and_gates_import_offline(self):
        # Execute the actual staging script and real native compilation. The three
        # production model files are not checked into Git; this fixture narrowly
        # substitutes the asset pin verifier only for synthetic test bytes, verifies
        # the unchanged exact manifest passed to it, and does not claim model proof.
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            assets, shim, bundle = root / "assets", root / "shim", root / "bundle"
            assets.mkdir(); shim.mkdir()
            for name in ("model.onnx", "vocab.json", "palette.bin"):
                (assets / name).write_bytes(b"synthetic fixture - not a production model")
            verifier = shim / "sha256sum"
            verifier.write_text(f"#!{sys.executable}\nimport pathlib,sys\n"
                                "assert sys.argv[1:] == ['--check', '--status']\n"
                                f"assert sys.stdin.read() == {PINS!r}\n"
                                "assert all(pathlib.Path(p).is_file() for p in ['model.onnx','vocab.json','palette.bin'])\n")
            verifier.chmod(0o700)
            env = {"PATH": str(shim) + os.pathsep + os.environ.get("PATH", os.defpath)}
            result = subprocess.run(["bash", str(STAGE), "render", str(assets), str(bundle)], env=env,
                                    capture_output=True, text=True, timeout=45)
            self.assertEqual(result.returncode, 0, result.stderr)
            for relative in (
                "scripts/creator_guest_transport_scope.py", "scripts/creator_portfolio_guest.py",
                "scripts/regular_native_read_batch.py", "scripts/firebase_library_legacy_assets.py",
                "scripts/firebase_library_source_snapshot.py", "scripts/firebase_expert_image_pages.py",
                "prototypes/expert-community-publisher/firestore_server.py",
                "prototypes/expert-community-publisher/expert_credit_projection.py",
                "prototypes/expert-community-publisher/expert_image_postcommit.py",
                "prototypes/expert-community-publisher/hosting/render/render_wsgi.py",
                "prototypes/expert-community-publisher/hosting/render/native_gallery_erasure.py",
                "prototypes/expert-community-publisher/recipe-v2/creator_portfolio_enrollment.py",
                "prototypes/regular-gallery-final-artifact/regular_content_replacement.py",
                "prototypes/regular-gallery-final-artifact/regular_firestore_contract.py",
                "prototypes/regular-gallery-final-artifact/direct_index.py",
                "prototypes/regular-gallery-final-artifact/regular_firebase_direct.py",
                "prototypes/regular-gallery-final-artifact/regular_web_projection.py",
            ):
                source=ROOT / relative
                installed=bundle/source.name
                self.assertEqual(installed.read_bytes(),source.read_bytes(),relative)
            self.assertTrue((bundle / "verified_assets/pointify-mp1.so").is_file())
            # Start only an isolated imported WSGI app with a dummy worker; no
            # ADC, real assets, Firebase calls, HTTP, provider build or deployment.
            probe = r'''
import os, socket, sys
from pathlib import Path
from time import monotonic
from unittest.mock import patch
root = Path(sys.argv[1]).resolve()
sys.path.insert(0, str(root))
def deny(*args, **kwargs):
    raise AssertionError("offline packaging fixture attempted network")
socket.create_connection = socket.getaddrinfo = deny
import creator_guest_transport_scope, creator_portfolio_guest, firestore_server, render_wsgi
for module in (creator_guest_transport_scope, creator_portfolio_guest, firestore_server, render_wsgi):
    assert Path(module.__file__).resolve().parent == root, module.__name__

def health_worker(environ, start):
    assert environ["PATH_INFO"] == "/healthz"
    start("200 OK", [])
    return [b"fixture"]

runtime = render_wsgi._PREVIEW_RENDER | {render_wsgi._CREATOR_GUEST_RUNTIME: "1"}
for env, active in ((runtime, False), (runtime | {render_wsgi._CREATOR_PINNED_PORTFOLIO: "01"}, False),
                    (runtime | {render_wsgi._CREATOR_PINNED_PORTFOLIO: "1"}, True)):
    with patch.dict(os.environ, env, clear=True), patch("render_wsgi.enabled", return_value=True), \
         patch("render_wsgi.staged_worker", return_value=health_worker), \
         patch("creator_portfolio_guest.make_creator_guest_wsgi", wraps=creator_portfolio_guest.make_creator_guest_wsgi) as mount, \
         patch("firestore_server.urlopen", side_effect=deny) as opening:
        app = render_wsgi.create_app()
        factory = mount.call_args.kwargs["portfolio_db_factory"]
        assert (factory is not None) is active
        assert mount.call_args.kwargs["enable_regular_share"] is False
        marker = []
        assert app({"PATH_INFO": "/healthz", "REQUEST_METHOD": "GET"}, lambda status, headers: marker.append(status)) == [b"fixture"]
        assert marker == ["200 OK"]
        if active:
            client = factory("a" * 32, monotonic() + 19)
            assert type(client.creator_guest_dependencies) is creator_guest_transport_scope.CreatorGuestDependencies
            assert client.creator_guest_alias == "a" * 32 and client.catalog_read_time is True
        opening.assert_not_called()
print("staged exact guest module, default-off startup and isolated activation construction verified")
'''
            imported = subprocess.run([sys.executable, "-I", "-c", probe, str(bundle)], env=env,
                                      capture_output=True, text=True, timeout=30)
            self.assertEqual(imported.returncode, 0, imported.stderr)
            self.assertIn("default-off startup and isolated activation construction verified", imported.stdout)


if __name__ == "__main__":
    unittest.main()
