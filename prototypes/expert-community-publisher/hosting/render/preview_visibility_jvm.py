"""Start the native bridge only in an explicitly approved post-fork Render worker."""
import hashlib
import os
from pathlib import Path
import re
import sys
from threading import Lock

_FACTORY = "com.alroy.pointify.preview.keystore.GoogleOnlyVisibilityAttestation"
_JVM = "jre/lib/server/libjvm.so"
_JAR = re.compile(r"verifier/[A-Za-z0-9_.-]+[.]jar")
_ROW = re.compile(r"([a-f0-9]{64})  (.+)")
_LOCK = Lock()
_BOOT = None


def check_runtime(root):
    folder = Path(root).resolve(strict=True)
    raw = (folder / "classpath.sha256").read_bytes()
    if len(raw) > 16384:
        raise ValueError("runtime manifest too large")
    files = {}
    for line in raw.decode("ascii").splitlines():
        match = _ROW.fullmatch(line)
        if not match:
            raise ValueError("invalid runtime manifest")
        digest, name = match.groups()
        if (name in files or name != _JVM and not _JAR.fullmatch(name)):
            raise ValueError("unexpected runtime file")
        file = folder / name
        if file.resolve(strict=True) != file or not file.is_file():
            raise ValueError("unexpected runtime path")
        with file.open("rb") as contents:
            if hashlib.file_digest(contents, "sha256").hexdigest() != digest:
                raise ValueError("runtime digest mismatch")
        files[name] = file
    if (_JVM not in files or "verifier/pointify-keystore-runtime.jar" not in files
            or not 2 <= len(files) <= 48
            or set(folder.glob("verifier/*.jar")) != set(files.values()) - {files.get(_JVM)}
            or not (folder / "python" / "jpype" / "__init__.py").is_file()):
        raise ValueError("incomplete runtime classpath")
    return folder, str(files.pop(_JVM)), [str(path) for path in sorted(files.values())]


def start_runtime(approved_runtime):
    """Exact staged bits only; no ambient JPype, JAVA_HOME or inherited JVM."""
    global _BOOT
    folder, jvm, jars = approved_runtime
    expected = os.getpid(), folder, jvm, tuple(jars)
    with _LOCK:
        if _BOOT is not None:
            return _BOOT == expected
        vendor = str(folder / "python")
        if "jpype" in sys.modules:
            return False
        sys.path.insert(0, vendor)
        try:
            import jpype
        finally:
            sys.path.remove(vendor)
        if (not Path(jpype.__file__).resolve().is_relative_to(vendor)
                or jpype.__version__ != "1.8.1" or jpype.isJVMStarted()):
            return False
        jpype.startJVM("-Xms16m", "-Xmx96m", "-XX:ActiveProcessorCount=1",
                       jvmpath=jvm, classpath=jars)
        if (str(jpype.JClass("java.lang.System").getProperty("java.runtime.version")) != "21.0.13+9-LTS"
                or int(jpype.JClass("java.lang.ProcessHandle").current().pid()) != os.getpid()):
            return False
        jpype.JClass(_FACTORY)
        _BOOT = expected
        return True


def start_worker_runtime(*, worker_pid, single_worker, preload):
    if (type(worker_pid) is not int or worker_pid != os.getpid()
            or single_worker is not True or preload is not False
            or os.environ.get("GOOGLE_CLOUD_PROJECT") != "pointify-community-preview"
            or os.environ.get("FIRESTORE_EMULATOR_HOST")
            or os.environ.get("FIREBASE_AUTH_EMULATOR_HOST")):
        return False
    try:
        return start_runtime(check_runtime(Path(__file__).parent / "native-visibility-runtime"))
    except Exception:
        return False
