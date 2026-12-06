#!/usr/bin/env bash
# Build the engine for the mobile hosts and place the artifacts where each build expects them.
#
# Amper packages native code from <module>/jniLibs/<abi>/, so the Android library has to be built
# for the device ABI and copied there before `./kotlin build -m androidApp` runs. A stale copy
# silently links the old symbols, which surfaces as UnsatisfiedLinkError at runtime, so this script
# always rebuilds and then verifies the JNI symbols are present in the copied file.
#
# The iOS app needs no copy step: `iosApp/module.xcodeproj` links the archive by path, picking the
# simulator or the device one per SDK. Cargo also writes a `libonyx_cli.dylib` next to each archive
# and the linker prefers it, which leaves the session symbols unresolved in the app, so the check
# below pins the archive and the C ABI it has to carry.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ENGINE="$ROOT/engine"
NDK="${ANDROID_NDK_HOME:-${ANDROID_HOME:-$HOME/Library/Android/sdk}/ndk/$(ls "${ANDROID_HOME:-$HOME/Library/Android/sdk}/ndk" 2>/dev/null | tail -1)}"
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/darwin-x86_64/bin"

echo "== Android (aarch64-linux-android) =="
CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$TOOLCHAIN/aarch64-linux-android21-clang" \
CARGO_TARGET_AARCH64_LINUX_ANDROID_AR="$TOOLCHAIN/llvm-ar" \
  cargo build --release --locked --manifest-path "$ENGINE/Cargo.toml" --no-default-features --target aarch64-linux-android

mkdir -p "$ROOT/androidApp/jniLibs/arm64-v8a"
cp "$ENGINE/target/aarch64-linux-android/release/libonyx_cli.so" "$ROOT/androidApp/jniLibs/arm64-v8a/"

count="$("$TOOLCHAIN/llvm-nm" -g --defined-only "$ROOT/androidApp/jniLibs/arm64-v8a/libonyx_cli.so" | grep -c 'Java_')"
if [ "$count" -ne 3 ]; then
  echo "error: expected 3 JNI symbols in the copied library, found $count" >&2
  exit 1
fi
echo "ok: 3 JNI symbols present in androidApp/jniLibs/arm64-v8a/libonyx_cli.so"

echo "== iOS (device + simulator) =="
cargo build --release --locked --manifest-path "$ENGINE/Cargo.toml" --no-default-features --target aarch64-apple-ios
cargo build --release --locked --manifest-path "$ENGINE/Cargo.toml" --no-default-features --target aarch64-apple-ios-sim

for target in aarch64-apple-ios aarch64-apple-ios-sim; do
  lib="$ENGINE/target/$target/release/libonyx_cli.a"
  # Apple's nm prints "Unknown attribute kind" for the DWARF that Rust's newer LLVM emits while
  # still listing every symbol, so its stderr is dropped and the symbols stay the evidence.
  count="$(nm -g --defined-only "$lib" 2>/dev/null | grep -cE ' T _onyx_(session_open|session_exchange|session_close|string_free)$' || true)"
  if [ "$count" -ne 4 ]; then
    echo "error: expected 4 session symbols in $lib, found $count" >&2
    exit 1
  fi
  echo "ok: C session ABI present in engine/target/$target/release/libonyx_cli.a"
done
