#!/usr/bin/env bash
# Builds the LiteRT-LM OpenAI-compatible server for Android using Google's prebuilt
# liblitert-lm.so C API library plus header-only cpp-httplib and nlohmann/json.
# On arm64-v8a it also bundles LiteRT's Apache-2.0 NPU dispatch libraries under dispatch/.
#
# The result isn't bundled in the APK: native/out/litertlm-runtime-<abi>.tar.gz is attached to
# the GitHub release and downloaded by phones that turn on local AI. Its SHA-256 goes into
# app/src/main/assets/litertlm-runtime.json, so the app only accepts the bundle it was built with.
#
#   native/build-litertlm.sh arm64-v8a x86_64
set -euo pipefail

LITERTLM_TAG=v0.21.0
CAPI_FILE="litert_lm_c_api-1.2.0.zip"
CAPI_URL="https://github.com/google-ai-edge/LiteRT-LM/releases/download/${LITERTLM_TAG}/${CAPI_FILE}"
CAPI_SHA256="798d425d570e70a2d505e64e22658cd7791cbc449259e2b40b15c0268faf03b7"

NPU_VERSION="2.5.0"
NPU_BASE="https://dl.google.com/android/maven2/com/google/ai/edge/litert"
NPU_QUALCOMM_SHA256="f7901259ad8889111fbeb62dc3ed5157345139eef66221f89afb2607ef7acdc2"
NPU_MEDIATEK_SHA256="c448bf7296be1f1c227f2366171442c014fb9c33af41c4e48729c33c481ce3df"
NPU_TENSOR_SHA256="59d8d5ca02987f7b593085f4796626ed3fb3dff72fff93322b928eca937c519c"

HTTPLIB=(v0.72.0 573302761d94ac186b892938e112fec4e337f6da)
NLOHMANN_JSON=(v3.12.0 55f93686c01528224f448c19128836e7df245f72)
API=28

here="$(cd "$(dirname "$0")" && pwd)"
work="$here/.work/litertlm"
out="$here/out"
assets="$(dirname "$here")/app/src/main/assets"
src="$here/litertlm-server"

sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
ndk="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [[ -z "$ndk" ]]; then
  ndk="$(ls -d "$sdk"/ndk/* 2>/dev/null | sort -V | tail -1 || true)"
fi
[[ -d "$ndk" ]] || { echo "Android NDK not found; set ANDROID_NDK_HOME" >&2; exit 1; }
toolchain="$ndk/build/cmake/android.toolchain.cmake"

cmake_bin="$(command -v cmake || ls -d "$sdk"/cmake/*/bin/cmake 2>/dev/null | sort -V | tail -1 || true)"
[[ -x "$cmake_bin" ]] || { echo "cmake not found" >&2; exit 1; }
ninja_bin="$(command -v ninja || ls -d "$sdk"/cmake/*/bin/ninja 2>/dev/null | sort -V | tail -1 || true)"
[[ -x "$ninja_bin" ]] || { echo "ninja not found" >&2; exit 1; }

if (($#)); then abis=("$@"); else abis=(arm64-v8a x86_64); fi

fetch_repo() {
  local repo=$1 tag=$2 dir=$3 commit=$4
  if [[ ! -d "$dir" ]]; then
    git clone -q --depth 1 --branch "$tag" "https://github.com/$repo.git" "$dir"
  fi
  local got
  got="$(git -C "$dir" rev-parse HEAD)"
  [[ "$got" == "$commit" ]] || { echo "$repo $tag is $got, expected $commit" >&2; exit 1; }
}

fetch_file() {
  local url=$1 dest=$2 want=$3
  if [[ -f "$dest" ]]; then
    local got
    got="$(sha256sum "$dest" | cut -d' ' -f1)"
    if [[ "$got" == "$want" ]]; then return 0; fi
    rm -f "$dest"
  fi
  echo "Downloading $(basename "$dest")..."
  curl -sSL -o "$dest" "$url"
  local got
  got="$(sha256sum "$dest" | cut -d' ' -f1)"
  [[ "$got" == "$want" ]] || { echo "$(basename "$dest") sha256 mismatch: got $got, want $want" >&2; rm -f "$dest"; exit 1; }
}

mkdir -p "$work" "$out"
cd "$work"

fetch_repo yhirose/cpp-httplib "${HTTPLIB[0]}" cpp-httplib "${HTTPLIB[1]}"
fetch_repo nlohmann/json "${NLOHMANN_JSON[0]}" nlohmann-json "${NLOHMANN_JSON[1]}"
fetch_file "$CAPI_URL" "$work/$CAPI_FILE" "$CAPI_SHA256"

# Extract LiteRT-LM headers, license, and Android libraries.
capi_dir="$work/capi"
if [[ ! -d "$capi_dir/include" ]]; then
  rm -rf "$capi_dir"; mkdir -p "$capi_dir"
  unzip -q "$work/$CAPI_FILE" 'LICENSE' 'include/*' 'lib/android_arm64/*' 'lib/android_x86_64/*' -d "$capi_dir"
fi

# Fetch verified LiteRT NPU runtime AARs (arm64-v8a dispatch libs, Apache-2.0).
dispatch_src="$work/dispatch"
if [[ ! -f "$dispatch_src/libLiteRtDispatch_Qualcomm.so" ]] || \
   [[ ! -f "$dispatch_src/libLiteRtDispatch_MediaTek.so" ]] || \
   [[ ! -f "$dispatch_src/libLiteRtDispatch_GoogleTensor.so" ]]; then
  rm -rf "$dispatch_src"; mkdir -p "$dispatch_src"
  fetch_file "${NPU_BASE}/litert-npu-runtime-qualcomm/${NPU_VERSION}/litert-npu-runtime-qualcomm-${NPU_VERSION}.aar" \
    "$work/npu-qualcomm.aar" "$NPU_QUALCOMM_SHA256"
  fetch_file "${NPU_BASE}/litert-npu-runtime-mediatek/${NPU_VERSION}/litert-npu-runtime-mediatek-${NPU_VERSION}.aar" \
    "$work/npu-mediatek.aar" "$NPU_MEDIATEK_SHA256"
  fetch_file "${NPU_BASE}/litert-npu-runtime-google-tensor/${NPU_VERSION}/litert-npu-runtime-google-tensor-${NPU_VERSION}.aar" \
    "$work/npu-google-tensor.aar" "$NPU_TENSOR_SHA256"
  unzip -j -q "$work/npu-qualcomm.aar" 'jni/arm64-v8a/libLiteRtDispatch_Qualcomm.so' -d "$dispatch_src"
  unzip -j -q "$work/npu-mediatek.aar" 'jni/arm64-v8a/libLiteRtDispatch_MediaTek.so' -d "$dispatch_src"
  unzip -j -q "$work/npu-google-tensor.aar" 'jni/arm64-v8a/libLiteRtDispatch_GoogleTensor.so' -d "$dispatch_src"
fi

manifest="{\"litertlm\": \"$LITERTLM_TAG\", \"abis\": {"
first=1
for abi in "${abis[@]}"; do
  echo "== LiteRT-LM $LITERTLM_TAG server for $abi"
  case "$abi" in
    arm64-v8a) arch="android_arm64" ;;
    x86_64) arch="android_x86_64" ;;
    *) echo "Unsupported ABI: $abi" >&2; exit 1 ;;
  esac

  rm -rf "build-$abi"
  "$cmake_bin" -S "$src" -B "build-$abi" -G Ninja \
    -DCMAKE_MAKE_PROGRAM="$ninja_bin" \
    -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_TOOLCHAIN_FILE="$toolchain" \
    -DANDROID_ABI="$abi" \
    -DANDROID_PLATFORM="android-$API" \
    -DANDROID_STL=c++_static \
    -DLITERTLM_INCLUDE_DIR="$capi_dir/include" \
    -DLITERTLM_LIB_PATH="$capi_dir/lib/$arch/liblitert-lm.so" \
    -DHTTPLIB_INCLUDE_DIR="$work/cpp-httplib" \
    -DNLOHMANN_JSON_INCLUDE_DIR="$work/nlohmann-json/single_include"
  "$cmake_bin" --build "build-$abi" --parallel

  bundle="$work/bundle-$abi"
  rm -rf "$bundle"; mkdir -p "$bundle"
  cp "build-$abi/litertlm-server" "$bundle/"
  cp "$capi_dir/lib/$arch/liblitert-lm.so" "$bundle/"
  cp "$capi_dir/LICENSE" "$bundle/LICENSE"
  if [[ "$abi" == "arm64-v8a" ]]; then
    mkdir -p "$bundle/dispatch"
    cp "$dispatch_src"/*.so "$bundle/dispatch/"
  fi
  "$ndk"/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip --strip-unneeded "$bundle/litertlm-server" 2>/dev/null || true

  tarball="$out/litertlm-runtime-$abi.tar.gz"
  tar --sort=name --owner=0 --group=0 --numeric-owner --mtime=@0 -C "$bundle" -czf "$tarball" .
  sha="$(sha256sum "$tarball" | cut -d' ' -f1)"
  size="$(stat -c %s "$tarball")"
  echo "$abi: $(basename "$tarball") $size bytes $sha"
  ((first)) || manifest+=", "
  first=0
  manifest+="\"$abi\": {\"file\": \"$(basename "$tarball")\", \"sha256\": \"$sha\", \"bytes\": $size}"
done
manifest+="}}"
echo "$manifest" > "$assets/litertlm-runtime.json"
echo "wrote $assets/litertlm-runtime.json"
