#!/usr/bin/env bash
# Private model-free verification: declares exact ABI, CPU backend and dependency sources.
set -euo pipefail
export LC_ALL=C
export GIT_TERMINAL_PROMPT=0
kit=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
sd='1f843098c1f25f432846aa7e4fc11011b53ff51c'
ggml='5db9ef67837ac4595b7d1470ef8070bf6c69b0f3'
ndk_version='28.2.13676358'
ort_sha='82048d1f462218adae4ba76477089ab0ba76093d84f733540066db1a8ba6b827'
cmake_sha='0dc2e9a6860f06bf10bd8fadc03e35d9eeb4df46e33763a7e480e987758f385c'
ninja_sha='5749cbc4e668273514150a80e387a957f933c6ed3f5f11e03fb30955e2bbead6'
name='libpointify_expert_probe.so'

fetch() {
    local url=$1 dest=$2 digest=$3
    curl --fail --silent --show-error --location --proto '=https' --proto-redir '=https' \
        --retry 2 --max-time 300 "$url" --output "$dest"
    printf '%s  %s\n' "$digest" "$dest" | sha256sum --check --status
}

clone_pin() {
    local url=$1 dest=$2 commit=$3
    git init --quiet "$dest"
    git -C "$dest" fetch --quiet --depth 1 --no-tags "$url" "$commit"
    git -C "$dest" checkout --quiet --detach FETCH_HEAD
    [[ $(git -C "$dest" rev-parse HEAD) == "$commit" ]]
}

check_pin() {
    [[ $(git -C "$1" rev-parse HEAD) == "$sd" ]]
    [[ $(git -C "$1" ls-tree HEAD -- ggml | awk '{print $3}') == "$ggml" ]]
}

apply_patches() {
    local patched=$1
    for patch in engine-vocab-split.patch android-explicit-set.patch; do
        git -C "$patched" apply --check "$kit/$patch"
        git -C "$patched" apply "$kit/$patch"
    done
}

check_local_source() (
    source=$1
    check_pin "$source"
    work=$(mktemp -d)
    trap 'rm -rf -- "$work"' EXIT
    mkdir -p "$work/clean" "$work/patched"
    git -C "$source" archive HEAD | tar -xf - -C "$work/clean"
    cp -a "$work/clean/." "$work/patched/"
    # Preserve pin verification without mutating the existing upstream checkout.
    git -C "$work/patched" init --quiet
    apply_patches "$work/patched"
    python3 "$kit/verify_engine_vocab_split.py" "$source" "$work/patched"
)

toolchain() {
    local ndk_dir=$1
    grep -qx "Pkg.Revision = $ndk_version" "$ndk_dir/source.properties"
    echo "$ndk_dir/toolchains/llvm/prebuilt/linux-x86_64/bin"
}

link_native() {
    local ndk_bin=$1 engine=$2 build=$3 dest=$4
    mkdir -p "$(dirname "$dest")"
    "$ndk_bin/aarch64-linux-android29-clang++" \
        -std=c++17 -O2 -fPIC -fvisibility=hidden -shared -static-libstdc++ \
        -I "$engine/include" "$kit/raster_jni.cpp" \
        -Wl,--exclude-libs,ALL -Wl,--no-undefined -Wl,-soname,"$name" \
        -Wl,-z,max-page-size=16384,-z,common-page-size=16384 \
        -Wl,--start-group "$build/libstable-diffusion.a" \
        "$build/ggml/src/libggml.a" "$build/ggml/src/libggml-cpu.a" \
        "$build/ggml/src/libggml-base.a" -Wl,--end-group -lm -ldl -o "$dest"
    "$ndk_bin/llvm-strip" --strip-unneeded "$dest"
    python3 "$kit/verify-elf.py" "$dest"
}

configure_native() {
    local ndk=$1 engine=$2 build_dir=$3 cmake=$4 ninja=$5
    toolchain "$ndk" >/dev/null
    check_pin "$engine"
    "$cmake" -S "$engine" -B "$build_dir" -G Ninja \
        -DCMAKE_MAKE_PROGRAM="$ninja" \
        -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
        -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
        -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-29 -DANDROID_STL=c++_static \
        -DSD_BUILD_EXAMPLES=OFF -DSD_SERVER_BUILD_FRONTEND=OFF -DSD_OPENSSL=OFF -DSD_BUILD_BORINGSSL=OFF \
        -DSD_BUILD_SHARED_LIBS=OFF -DSD_BUILD_SHARED_GGML_LIB=OFF -DSD_BUILD_PCH=OFF \
        -DSD_WEBP=OFF -DSD_WEBM=OFF -DGGML_NATIVE=OFF -DGGML_OPENMP=OFF -DGGML_CCACHE=OFF \
        -DFETCHCONTENT_FULLY_DISCONNECTED=ON
}

build() {
    local ndk=$1 out=$2 ndk_bin work upstream engine
    [[ $(uname -m) == x86_64 && $(uname -s) == Linux ]]
    ndk_bin=$(toolchain "$ndk")
    mkdir -m 700 "$out"  # Intentionally require a fresh output directory.
    out=$(cd -- "$out" && pwd)
    work="$out/source-build"
    mkdir "$work"
    upstream="$work/upstream"
    engine="$work/patched"
    clone_pin https://github.com/leejet/stable-diffusion.cpp.git "$upstream" "$sd"
    check_pin "$upstream"
    git -C "$upstream" worktree add --quiet --detach "$engine" "$sd"
    clone_pin https://github.com/leejet/ggml.git "$engine/ggml" "$ggml"
    apply_patches "$engine"
    python3 "$kit/verify_engine_vocab_split.py" "$upstream" "$engine"

    fetch https://github.com/Kitware/CMake/releases/download/v3.31.12/cmake-3.31.12-linux-x86_64.tar.gz \
        "$work/cmake.tar.gz" "$cmake_sha"
    fetch https://github.com/ninja-build/ninja/releases/download/v1.13.2/ninja-linux.zip \
        "$work/ninja.zip" "$ninja_sha"
    tar -xf "$work/cmake.tar.gz" -C "$work"
    unzip -q "$work/ninja.zip" -d "$work/ninja"
    local cmake="$work/cmake-3.31.12-linux-x86_64/bin/cmake"
    configure_native "$ndk" "$engine" "$work/build" "$cmake" "$work/ninja/ninja"
    "$cmake" --build "$work/build" --target stable-diffusion --parallel 2
    link_native "$ndk_bin" "$engine" "$work/build" "$out/$name"
    fetch https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/1.23.2/onnxruntime-android-1.23.2.aar \
        "$out/onnxruntime-android.aar" "$ort_sha"
    fetch https://raw.githubusercontent.com/microsoft/onnxruntime/v1.23.2/LICENSE \
        "$out/onnxruntime-license.txt" '2f07c72751aed99790b8a4869cf2311df85a860b22ded05fa22803587a48922c'
    fetch https://raw.githubusercontent.com/microsoft/onnxruntime/v1.23.2/ThirdPartyNotices.txt \
        "$out/onnxruntime-third-party.txt" 'e9e90971a8e75a9a8ac0c6412e29c1202d079998389915aa485f46c816c3b4cc'
    # The pinned diffusion source names these vendored library licenses.
    # Freeze the expected license bytes even for upstream references without a release tag.
    fetch https://raw.githubusercontent.com/nlohmann/json/v3.11.2/LICENSE.MIT \
        "$out/json-license.txt" '86b998c792894ccb911a1cb7994f7a9652894e7a094c0b5e45be2f553f45cf14'
    fetch https://raw.githubusercontent.com/kuba--/zip/master/LICENSE.txt \
        "$out/zip-license.txt" '6c1643ab0353b42030e903654fdb3845570b741da5ffafcaf9d305e8ec79a4a0'
    fetch https://raw.githubusercontent.com/yhirose/cpp-httplib/v0.28.0/LICENSE \
        "$out/httplib-license.txt" '4b45cbe16d7b71b89ae6127e26e0d90a029198ca5e958ad8e3d0b8bbed364d8b'
    fetch https://raw.githubusercontent.com/nothings/stb/master/LICENSE \
        "$out/stb-license.txt" 'eb36e45c704dd0b59730115523e089b051852625b4db0a6fe76c991900af20e7'
    sha256sum "$out/$name" "$out/onnxruntime-android.aar"
}

case "${1:-}" in
    build) [[ $# == 3 ]]; build "$2" "$3" ;;
    check-source) [[ $# == 2 ]]; check_local_source "$2" ;;
    configure-local) [[ $# == 6 ]]; configure_native "$2" "$3" "$4" "$5" "$6" ;;
    relink-local) [[ $# == 5 ]]; check_pin "$3"; link_native "$(toolchain "$2")" "$3" "$4" "$5" ;;
    *) echo "Usage: $0 build NDK_DIR NEW_OUTPUT | check-source PINNED_CLEAN_REPO | configure-local NDK_DIR PATCHED_ENGINE NEW_BUILD CMAKE NINJA | relink-local NDK_DIR PATCHED_ENGINE MATCHING_ARCHIVES OUTPUT" >&2; exit 2 ;;
esac
