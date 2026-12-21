#!/usr/bin/env bash
set -euo pipefail
# No service is enabled by building these bytes.
test "$#" = 1
dest="$(realpath "$1")"
test -d "$dest"
test ! -e "$dest/native-visibility-runtime"
test "$(uname -m)" = x86_64
abi="$(python -I -c 'import sys,sysconfig; assert sys.implementation.name == "cpython" and sys.platform == "linux" and sysconfig.get_config_var("Py_GIL_DISABLED") in (None, 0, "0"); print("cp%d%d" % sys.version_info[:2])')"
case "$abi" in
  cp312) wheel='https://files.pythonhosted.org/packages/45/ab/03fd68084e1ccc45fe9df1c61b4fd1b10020d256b4ae62d3e1d609086cac/jpype1-1.8.1-cp312-cp312-manylinux_2_24_x86_64.manylinux_2_28_x86_64.whl'
         wheel_sha='31007cadaed1296e945920bc9a7d2bc4b109be5a231078878a3eb2e7cd3740a1' ;;
  cp314) wheel='https://files.pythonhosted.org/packages/17/60/a62f47c1f40efc72743ef3dcf57f752a4d42952da1221797e3e3bd9d56b1/jpype1-1.8.1-cp314-cp314-manylinux_2_24_x86_64.manylinux_2_28_x86_64.whl'
         wheel_sha='5fd3eff757e30d8060ffa83ccae48cdcd134cca7ddb907db574a3539d1de3953' ;;
  *) echo 'Unsupported native visibility CPython ABI' >&2; exit 1 ;;
esac
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../../.." && pwd -P)"
p="$repo/prototypes/preview-keystore"
tmp="$(mktemp -d "$dest/.native-runtime.XXXXXX")"
trap 'rm -rf -- "$tmp"' EXIT
upstream="$tmp/upstream"
sha=621149c4ebaeeea844d6f43098687c73c4d370a3
git init -q "$upstream"
git -C "$upstream" fetch -q --depth=1 https://github.com/android/keyattestation.git "$sha"
git -C "$upstream" checkout -q --detach FETCH_HEAD
test "$(git -C "$upstream" rev-parse HEAD)" = "$sha"
jdk_archive="$tmp/jdk.tar.gz"
jdk="$tmp/jdk"
curl --proto '=https' --proto-redir '=https' --fail --silent --show-error --location --max-time 90 'https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.13%2B9/OpenJDK21U-jdk_x64_linux_hotspot_21.0.13_9.tar.gz' -o "$jdk_archive"
printf '%s  %s\n' d7f5d5cf865a2902b70ff549b97586a7d3f234e016f041ab447ea740c7d66d1c "$jdk_archive" | sha256sum -c -
mkdir "$jdk"
tar xzf "$jdk_archive" -C "$jdk" --strip-components=1
export JAVA_HOME="$jdk"
export PATH="$jdk/bin:$PATH"
context="$tmp/runtime"
project="$tmp/project"
mkdir -p "$project/src/main/java" "$context/verifier" "$context/jre"
git -C "$upstream" archive "$sha" | tar -x -C "$project"
# Upstream v0.4 puts synthetic cert factories and fixed fixture roots in main/testing.
# They are excluded before compilation and the output jar scan below remains mandatory.
test -f "$project/src/main/kotlin/testing/KeyAttestationCertFactory.kt"
rm -r -- "$project/src/main/kotlin/testing"
if grep -R -nE 'com[.]android[.]keyattestation[.]verifier[.]testing|KeyAttestationCertFactory|hardcodedRoot' "$project/src/main"; then
  echo "Runtime source unexpectedly references upstream fixture trust"; exit 1
fi
# The previous clean hosted job received HTTP 429 on this transitive plugin coordinate.
# Pre-stage only its exact bytes from Google's documented Maven Central replica.
# All other build dependencies still use the upstream repositories/settings.
central='https://maven-central.storage-download.googleapis.com/maven2'
mirror="$project/verified-central-fixture"
for artifact in \
  com/google/code/gson/gson/2.10.1/gson-2.10.1.pom \
  com/google/code/gson/gson/2.10.1/gson-2.10.1.jar \
  com/google/code/gson/gson-parent/2.10.1/gson-parent-2.10.1.pom; do
  target="$mirror/$artifact"
  mkdir -p "$(dirname "$target")"
  # Maven Central publishes SHA-1 sidecars for these immutable historical coordinates.
  sidecar="$(curl --proto '=https' --fail --silent --show-error --max-time 15 "$central/$artifact.sha1")"
  digest="${sidecar%%[[:space:]]*}"
  [[ "$digest" =~ ^[a-fA-F0-9]{40}$ ]]
  curl --proto '=https' --fail --silent --show-error --max-time 15 "$central/$artifact" -o "$target"
  printf '%s  %s\n' "$digest" "$target" | sha1sum -c -
done
cp "$project/settings.gradle.kts" "$project/settings-upstream.gradle.kts"
cat > "$project/settings.gradle.kts" <<'KOTLIN'
pluginManagement {
  repositories {
    exclusiveContent {
      forRepository {
        maven {
          url = uri("verified-central-fixture")
          metadataSources { mavenPom(); ignoreGradleMetadataRedirection() }
        }
      }
      filter {
        includeVersion("com.google.code.gson", "gson", "2.10.1")
        includeVersion("com.google.code.gson", "gson-parent", "2.10.1")
      }
    }
    gradlePluginPortal()
  }
}
KOTLIN
cat "$project/settings-upstream.gradle.kts" >> "$project/settings.gradle.kts"
cp "$p/KeystorePossession.java" "$project/src/main/java/"
cp "$p/PreviewKeystoreCandidate.kt" "$p/wire/KeystoreEnvelopeVerifier.kt" "$p/wire/GoogleOnlyVisibilityAttestation.kt" "$project/src/main/kotlin/"
cat >>"$project/build.gradle.kts" <<'KOTLIN'

tasks.register<Copy>("exportPackagingRuntime") {
  dependsOn(tasks.named("jar"))
  from(tasks.named("jar"))
  from(configurations.runtimeClasspath)
  into(layout.buildDirectory.dir("packaging-runtime"))
}
KOTLIN
(cd "$project"; "$upstream/gradlew" --no-daemon --console=plain --no-configuration-cache exportPackagingRuntime)
find "$project/build/packaging-runtime" -maxdepth 1 -type f -name '*.jar' -exec cp '{}' "$context/verifier/" \;
mapfile -t artifacts < <(find "$context/verifier" -maxdepth 1 -type f -name '*.jar')
for jar in "${artifacts[@]}"; do
  content="$("$jdk/bin/jar" tf "$jar")"
  if grep -Eq '(^|/)com/android/keyattestation/verifier/testing/|BridgeFixture|PointifyKeystoreInteropTest|KeyAttestationCertFactory|PointifyKeystoreEnvelopeTest|ContainerVerifier' <<<"$content"; then
    echo "Synthetic trust/test classes must not be packaged"; exit 1
  fi
  if grep -q '^com/alroy/pointify/preview/keystore/GoogleOnlyVisibilityAttestation.class$' <<<"$content"; then
    mv "$jar" "$context/verifier/pointify-keystore-runtime.jar"
  fi
done
test -f "$context/verifier/pointify-keystore-runtime.jar"
uri='https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.13%2B9/OpenJDK21U-jre_x64_linux_hotspot_21.0.13_9.tar.gz'
archive="$project/jre.tar.gz"
curl --proto '=https' --proto-redir '=https' --fail --silent --show-error --location --max-time 60 "$uri" -o "$archive"
printf '%s  %s\n' a535a1df9c6284d9618872984e026ae0352d1f7e9e0605425c0e6114f47351dd "$archive" | sha256sum -c -
tar xzf "$archive" -C "$context/jre" --strip-components=1
printf 'JPype1 @ %s --hash=sha256:%s\n' "$wheel" "$wheel_sha" > "$tmp/requirements.txt"
cat >> "$tmp/requirements.txt" <<'REQ'
packaging @ https://files.pythonhosted.org/packages/ba/7b/5504f91c9c2733f693d7759e50ede5d27119d4da7e5836c46d3b5ff81d56/packaging-26.4-py3-none-any.whl --hash=sha256:81383611a09c1bc0b08b76e0fd5829d7c6824c65b27a6aee339da133f4233ea2
REQ
python -m pip --isolated install --no-deps --only-binary=:all: --require-hashes --no-cache-dir --retries 0 --timeout 20 --target "$context/python" -r "$tmp/requirements.txt"
(
  cd "$context"
  sha256sum jre/lib/server/libjvm.so verifier/*.jar > classpath.sha256
)
PYTHONDONTWRITEBYTECODE=1 python -I - "$dest" "$context" <<'PYTHON'
import sys
sys.path.insert(0, sys.argv[1])
from preview_visibility_jvm import check_runtime, start_runtime
assert start_runtime(check_runtime(sys.argv[2]))
PYTHON
mv -T -- "$context" "$dest/native-visibility-runtime"
