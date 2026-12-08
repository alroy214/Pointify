"""Check tracked config files and the actual isolated adapter release AAR. No cloud calls."""
from pathlib import Path
import io
import re
import subprocess
import zipfile

root = Path(__file__).resolve().parents[2]
tracked = subprocess.check_output(["git", "-C", str(root), "ls-files"], text=True).splitlines()
bad = [p for p in tracked if re.search(r"(^|/)google-services[^/]*\.json$|(^|/)\.firebaserc$|\.(jks|keystore|p12|pem)$|(^|/)(service-account[^/]*\.json|application_default_credentials\.json)$", p, re.I)]
assert not bad, "Unexpected tracked configuration/credential filenames: " + ", ".join(bad)
adapter = root / "community-feature/firebase-adapter"
for workflow in sorted((root / ".github/workflows").glob("community-*.yml")):
    raw = workflow.read_text(encoding="utf-8")
    assert not re.search(r"\$\{\{\s*secrets\.|GOOGLE_APPLICATION_CREDENTIALS|FIREBASE_TOKEN|firebase login", raw), workflow.name + ": unexpected live credential injection"
for source in (adapter / "src/main").rglob("*.kt"):
    raw = source.read_text(encoding="utf-8")
    assert not re.search(r"AIza[0-9A-Za-z_-]{35}|useEmulator\(|PlayIntegrityAppCheckProviderFactory|FirebaseAppCheck", raw), source.name + ": unexpected credential or emulator/attestation initialization"
aar = adapter / "build/outputs/aar/firebase-adapter-release.aar"
assert aar.is_file(), "Release AAR not found"
with zipfile.ZipFile(aar) as package:
    manifest = package.read("AndroidManifest.xml")
    assert b'usesCleartextTraffic="true"' not in manifest, "Cleartext enabled in release AAR"
    with zipfile.ZipFile(io.BytesIO(package.read("classes.jar"))) as classes:
        blobs = b"\n".join(classes.read(n) for n in classes.namelist() if n.endswith(".class"))
        for marker in [b"demo-pointify-community", b"pointify-demo-", b"10.0.2.2", b"fake-demo-key", b"DemoOnly-Pointify", b"forDemoEmulator", b"PlayIntegrityAppCheckProviderFactory", b"FirebaseAppCheck"]:
            assert marker not in blobs, "Release AAR contains prohibited test/attestation marker: " + marker.decode()
        assert not re.search(rb"AIza[0-9A-Za-z_-]{35}", blobs), "Unexpected live API key in release AAR"
print("PASS: tracked configuration, CI credential separation, release AAR manifest and class markers")
