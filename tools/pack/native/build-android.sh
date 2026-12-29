#!/usr/bin/env bash
# Build-time JNI library compilation; not part of watch face runtime compilation.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
output="$(mkdir -p "$1" && cd "$1" && pwd)"
assets="$(mkdir -p "$2" && cd "$2" && pwd)"
abis="${FASTWWF_ANDROID_ABIS:-arm64-v8a,x86_64,armeabi-v7a}"
ndk="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [[ -z "$ndk" ]]; then
  sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
  ndk="$sdk/ndk/29.0.14206865"
fi
case "$(uname -s)" in
  Linux) host=linux-x86_64 ;;
  Darwin) host=darwin-x86_64 ;;
  *) echo "Native build script requires Linux/macOS; use an equivalent NDK toolchain on Windows." >&2; exit 1 ;;
esac
bin="$ndk/toolchains/llvm/prebuilt/$host/bin"
[[ -d "$bin" ]] || { echo "NDK r29 toolchain not found; set ANDROID_NDK_HOME" >&2; exit 1; }
command -v cargo >/dev/null
command -v rustup >/dev/null
command -v "${PROTOC:-protoc}" >/dev/null || { echo "Host protoc required (29.3 tested)" >&2; exit 1; }
"$here/prepare-pack.sh"
cd "$here"
export CARGO_TARGET_DIR="${CARGO_TARGET_DIR:-$here/target}"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$bin/aarch64-linux-android26-clang"
export CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER="$bin/armv7a-linux-androideabi26-clang"
export CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER="$bin/x86_64-linux-android26-clang"
export CARGO_TARGET_I686_LINUX_ANDROID_LINKER="$bin/i686-linux-android26-clang"
IFS=',' read -ra abi_list <<< "$abis"
for abi in "${abi_list[@]}"; do
  case "$abi" in
    arm64-v8a) target=aarch64-linux-android ;;
    armeabi-v7a) target=armv7-linux-androideabi ;;
    x86_64) target=x86_64-linux-android ;;
    x86) target=i686-linux-android ;;
    *) echo "Unknown Android ABI: $abi" >&2; exit 1 ;;
  esac
  rustup target add "$target"
  cargo build --locked --release --target "$target"
  mkdir -p "$output/$abi"
  install -m 0644 "$CARGO_TARGET_DIR/$target/release/libfastwwf_pack.so" "$output/$abi/libfastwwf_pack.so"
done
cargo metadata --locked --format-version 1 > "$CARGO_TARGET_DIR/fastwwf-cargo-metadata.json"
python3 "$here/collect-notices.py" "$CARGO_TARGET_DIR/fastwwf-cargo-metadata.json" "$assets/fastwwf/licenses"
install -m 0644 "$here/UPSTREAM-LICENSE.txt" "$assets/fastwwf/licenses/GOOGLE-PACK-LICENSE.txt"
install -m 0644 "$here/NOTICE.txt" "$assets/fastwwf/licenses/NOTICE.txt"
