#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
NDK="${ANDROID_NDK_HOME:-${NDK_HOME:-$SDK/ndk/27.2.12479018}}"
HOST_TAG="${NDK_HOST_TAG:-linux-x86_64}"
TOOL="$NDK/toolchains/llvm/prebuilt/$HOST_TAG"
[[ -d "$TOOL" ]] || { echo "Set ANDROID_NDK_HOME to NDK 27.2.12479018"; exit 1; }
cd "$ROOT/native"
# Android's libc already implements pthreads; unrar_sys emits -lpthread on Unix hosts.
mkdir -p target/android-shims
"$TOOL/bin/llvm-ar" rcs "$PWD/target/android-shims/libpthread.a"
for arch in "${@:-aarch64-linux-android}"; do
  case "$arch" in
    aarch64-linux-android) abi=arm64-v8a ;;
    x86_64-linux-android) abi=x86_64 ;;
    *) echo "Unsupported target $arch"; exit 1 ;;
  esac
  var="${arch//-/_}"; upper="${var^^}"
  rustup target add "$arch"
  export "CC_$var=$TOOL/bin/${arch}26-clang"
  export "CXX_$var=$TOOL/bin/${arch}26-clang++"
  export "AR_$var=$TOOL/bin/llvm-ar"
  export "CARGO_TARGET_${upper}_LINKER=$TOOL/bin/${arch}26-clang"
  export "CARGO_TARGET_${upper}_RUSTFLAGS=-Lnative=$PWD/target/android-shims -Clink-arg=-Wl,-z,max-page-size=16384 -Clink-arg=-Wl,--start-group -Clink-arg=-lc++_static -Clink-arg=-lc++abi -Clink-arg=-Wl,--end-group"
  cargo build --release --locked --target "$arch"
  mkdir -p "$ROOT/app/src/main/jniLibs/$abi"
  cp "target/$arch/release/librift_core.so" "$ROOT/app/src/main/jniLibs/$abi/"
  "$TOOL/bin/llvm-strip" --strip-unneeded "$ROOT/app/src/main/jniLibs/$abi/librift_core.so"
done
