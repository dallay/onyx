#!/usr/bin/env bash
# Build the engine for the mobile hosts and place the artifacts where each build expects them.
#
# Amper packages native code from <module>/jniLibs/<abi>/, so the Android library has to be built
# for the device ABI and copied there before `./kotlin build -m androidApp` runs. A stale copy
# silently links the old symbols, which surfaces as UnsatisfiedLinkError at runtime, so this script
# always rebuilds and then verifies the JNI symbols are present in the copied file.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ENGINE="$ROOT/engine"
NDK="${ANDROID_NDK_HOME:-${ANDROID_HOME:-$HOME/Library/Android/sdk}/ndk/$(ls "${ANDROID_HOME:-$HOME/Library/Android/sdk}/ndk" 2>/dev/null | tail -1)}"
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/darwin-x86_64/bin"

echo "== Android (aarch64-linux-android) =="
CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$TOOLCHAIN/aarch64-linux-android21-clang" \
CARGO_TARGET_AARCH64_LINUX_ANDROID_AR="$TOOLCHAIN/llvm-ar" \
  cargo build --release --locked --manifest-path "$ENGINE/Cargo.toml" --target aarch64-linux-android

mkdir -p "$ROOT/androidApp/jniLibs/arm64-v8a"
cp "$ENGINE/target/aarch64-linux-android/release/libonyx_cli.so" "$ROOT/androidApp/jniLibs/arm64-v8a/"

count="$("$TOOLCHAIN/llvm-nm" -g --defined-only "$ROOT/androidApp/jniLibs/arm64-v8a/libonyx_cli.so" | grep -c 'Java_')"
if [ "$count" -ne 3 ]; then
  echo "error: expected 3 JNI symbols in the copied library, found $count" >&2
  exit 1
fi
echo "ok: 3 JNI symbols present in androidApp/jniLibs/arm64-v8a/libonyx_cli.so"

echo "== iOS (device + simulator) =="
cargo build --release --locked --manifest-path "$ENGINE/Cargo.toml" --target aarch64-apple-ios
cargo build --release --locked --manifest-path "$ENGINE/Cargo.toml" --target aarch64-apple-ios-sim
echo "ok: ${ENGINE}/target/aarch64-apple-ios{,-sim}/release/libonyx_cli.a"
