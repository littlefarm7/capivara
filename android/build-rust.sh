#!/usr/bin/env bash
# Compila o núcleo Rust do Capivara como libcapivara.so para Android.
# Uso: bash build-rust.sh [arm64-v8a] [armeabi-v7a] [x86_64] [x86]
# Precisa do NDK (ANDROID_NDK_HOME, ou ANDROID_HOME/ndk/<versão>).
set -euo pipefail
cd "$(dirname "$0")"
ROOT="$(cd .. && pwd)"
API=24

NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [[ -z "$NDK" || ! -d "$NDK" ]]; then
  SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
  NDK="$(ls -d "$SDK"/ndk/* 2>/dev/null | sort -V | tail -1 || true)"
fi
[[ -d "$NDK" ]] || { echo "NDK não encontrado: defina ANDROID_NDK_HOME" >&2; exit 1; }
HOST_TAG="$(uname -s | tr '[:upper:]' '[:lower:]')-x86_64"
TC="$NDK/toolchains/llvm/prebuilt/$HOST_TAG/bin"
[[ -d "$TC" ]] || { echo "toolchain do NDK não encontrado em $TC" >&2; exit 1; }

ABIS=("$@")
[[ ${#ABIS[@]} -gt 0 ]] || ABIS=(arm64-v8a armeabi-v7a x86_64 x86)

for abi in "${ABIS[@]}"; do
  case "$abi" in
    arm64-v8a)   T=aarch64-linux-android;   CLANG=aarch64-linux-android$API-clang ;;
    x86_64)      T=x86_64-linux-android;    CLANG=x86_64-linux-android$API-clang ;;
    armeabi-v7a) T=armv7-linux-androideabi; CLANG=armv7a-linux-androideabi$API-clang ;;
    x86)         T=i686-linux-android;      CLANG=i686-linux-android$API-clang ;;
    *) echo "ABI desconhecida: $abi" >&2; exit 1 ;;
  esac
  rustup target add "$T" >/dev/null 2>&1 || true
  TU="$(echo "$T" | tr '[:lower:]-' '[:upper:]_')"
  export "CARGO_TARGET_${TU}_LINKER=$TC/$CLANG"
  export "CC_${T//-/_}=$TC/$CLANG"
  export "AR_${T//-/_}=$TC/llvm-ar"
  # Páginas de 16 KB (Android 15+).
  export "CARGO_TARGET_${TU}_RUSTFLAGS=-C link-arg=-Wl,-z,max-page-size=16384"
  echo "▶ $abi ($T)"
  (cd "$ROOT" && cargo rustc --lib --release --target "$T" --crate-type cdylib)
  mkdir -p "app/src/main/jniLibs/$abi"
  cp "$ROOT/target/$T/release/libcapivara.so" "app/src/main/jniLibs/$abi/libcapivara.so"
  "$TC/llvm-strip" --strip-unneeded "app/src/main/jniLibs/$abi/libcapivara.so" 2>/dev/null || true
done
echo "✔ libcapivara.so pronta em app/src/main/jniLibs"
