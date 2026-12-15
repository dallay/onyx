#!/usr/bin/env bash
set -euo pipefail

PROJECT_ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
SOURCE_ROOT="${ONYX_LIBVLC_SOURCE_DIR:-/Applications/VLC.app/Contents/MacOS}"
BUILD_ROOT="$PROJECT_ROOT/build/desktop-macos"
RUNTIME_ROOT="$BUILD_ROOT/app-content/libvlc"
RUNTIME_MARKER="$BUILD_ROOT/.onyx-runtime-generated"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home -v 21)}"

required_plugins=(
    libfilesystem_plugin.dylib
    libwav_plugin.dylib
    libmp4_plugin.dylib
    liblpcm_plugin.dylib
    libauhal_plugin.dylib
    libavcodec_plugin.dylib
    libswscale_plugin.dylib
    libaudio_format_plugin.dylib
    libfloat_mixer_plugin.dylib
    libvmem_plugin.dylib
)

fail() {
    printf 'Error: %s\n' "$1" >&2
    exit 1
}

require_arm64() {
    local binary="$1"
    local architectures
    architectures="$(lipo -archs "$binary")" || fail "Cannot read architecture of $binary."
    case " $architectures " in
        *" arm64 "*) ;;
        *) fail "$binary does not contain an arm64 slice." ;;
    esac
}

[[ "$(uname -s)" == "Darwin" ]] || fail "This build script requires macOS."
[[ "$(uname -m)" == "arm64" ]] || fail "This first desktop runtime targets macOS arm64."
[[ -d "$SOURCE_ROOT" ]] || fail "LibVLC source directory not found: $SOURCE_ROOT"
[[ -f "$SOURCE_ROOT/include/vlc/libvlc.h" ]] || fail "LibVLC headers not found under $SOURCE_ROOT/include."
[[ -f "$SOURCE_ROOT/lib/libvlc.dylib" ]] || fail "libvlc.dylib not found under $SOURCE_ROOT/lib."
[[ -f "$SOURCE_ROOT/lib/libvlccore.dylib" ]] || fail "libvlccore.dylib not found under $SOURCE_ROOT/lib."
[[ -d "$JAVA_HOME/include" && -d "$JAVA_HOME/include/darwin" ]] || fail "JNI headers not found under $JAVA_HOME/include."

vlc_version="$(/usr/libexec/PlistBuddy -c 'Print :CFBundleShortVersionString' "$SOURCE_ROOT/../Info.plist")"
[[ "$vlc_version" == "3.0.24" ]] || fail "Expected VLC 3.0.24; found $vlc_version."

for library in "$SOURCE_ROOT/lib/libvlc.dylib" "$SOURCE_ROOT/lib/libvlccore.dylib"; do
    require_arm64 "$library"
done
for plugin in "${required_plugins[@]}"; do
    [[ -f "$SOURCE_ROOT/plugins/$plugin" ]] || fail "Required approved plugin not found: $plugin"
    require_arm64 "$SOURCE_ROOT/plugins/$plugin"
done

if [[ -e "$RUNTIME_ROOT" ]]; then
    [[ -f "$RUNTIME_MARKER" ]] || fail "Refusing to overwrite an unrecognized runtime directory: $RUNTIME_ROOT"
    rm -rf -- "$RUNTIME_ROOT"
fi

mkdir -p \
    "$RUNTIME_ROOT/lib" \
    "$RUNTIME_ROOT/plugins" \
    "$RUNTIME_ROOT/native" \
    "$RUNTIME_ROOT/licenses" \
    "$BUILD_ROOT"
cp "$SOURCE_ROOT/lib/libvlc.dylib" "$RUNTIME_ROOT/lib/"
cp "$SOURCE_ROOT/lib/libvlccore.dylib" "$RUNTIME_ROOT/lib/"
for plugin in "${required_plugins[@]}"; do
    cp "$SOURCE_ROOT/plugins/$plugin" "$RUNTIME_ROOT/plugins/"
done
cp "$PROJECT_ROOT/desktopApp/native/macos/licenses/COPYING.LGPL-2.1.txt" "$RUNTIME_ROOT/licenses/"
cp "$PROJECT_ROOT/desktopApp/native/macos/licenses/THIRD_PARTY_NOTICES.md" "$RUNTIME_ROOT/licenses/"

clang \
    -dynamiclib \
    -Wall \
    -Wextra \
    -pthread \
    -I "$JAVA_HOME/include" \
    -I "$JAVA_HOME/include/darwin" \
    -I "$SOURCE_ROOT/include" \
    "$PROJECT_ROOT/desktopApp/native/macos/DesktopLibVlcNative.c" \
    -L "$RUNTIME_ROOT/lib" \
    -lvlc \
    -Wl,-rpath,@loader_path/../lib \
    -o "$RUNTIME_ROOT/native/libonyx_vlc.dylib"

codesign --force --sign - "$RUNTIME_ROOT/native/libonyx_vlc.dylib"
codesign --verify --strict "$RUNTIME_ROOT/native/libonyx_vlc.dylib"
codesign --verify --strict "$RUNTIME_ROOT/lib/libvlc.dylib"
codesign --verify --strict "$RUNTIME_ROOT/lib/libvlccore.dylib"
for plugin in "${required_plugins[@]}"; do
    codesign --verify --strict "$RUNTIME_ROOT/plugins/$plugin"
done

touch "$RUNTIME_MARKER"
printf 'Built the macOS arm64 LibVLC runtime at %s\n' "$RUNTIME_ROOT"
printf 'Use ONYX_LIBVLC_DIR=%s when running desktopApp.\n' "$RUNTIME_ROOT"