#!/usr/bin/env bash
# Build the engine for every host that ships it, and place each artifact where that host's build
# expects it.
#
# The desktop app runs `engine/target/release/onyx` as a child process, so the host release binary
# has to exist and has to be current: it is built here, and checked afterwards against the sources
# it is supposed to come from, because a binary older than them answers with an older protocol and
# the window then looks broken while the code is right.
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

echo "== Desktop (host, release) =="
# The default features include the `cli` feature, which is what builds the `onyx` binary the desktop
# app starts. The mobile builds above disable it on purpose; this one must not.
cargo build --release --locked --manifest-path "$ENGINE/Cargo.toml"

binary="$ENGINE/target/release/onyx"
if [ ! -x "$binary" ]; then
  echo "error: no executable engine binary at $binary after the build" >&2
  exit 1
fi

# The same rule the desktop app applies at launch, so a build that leaves the binary older than the
# sources fails here rather than as a mystery in the window: one modification-time comparison, no
# hashing and no extra process. Read line by line, so a checkout whose path contains a space still
# works.
stale=""
while IFS= read -r source; do
  if [ -e "$source" ] && [ "$source" -nt "$binary" ]; then
    stale="$source"
    break
  fi
done < <(
  printf '%s\n' "$ENGINE/Cargo.toml" "$ENGINE/Cargo.lock"
  [ -d "$ENGINE/src" ] && find "$ENGINE/src" -type f -name '*.rs'
  true
)
if [ -n "$stale" ]; then
  echo "error: $binary is older than $stale" >&2
  exit 1
fi
echo "ok: engine/target/release/onyx rebuilt and newer than every engine source"
