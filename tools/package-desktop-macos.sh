#!/usr/bin/env bash
set -euo pipefail

PROJECT_ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
BUILD_ROOT="$PROJECT_ROOT/build/desktop-macos"
KOTLIN_BUILD_ROOT="$BUILD_ROOT/kotlin"
PACKAGE_DEST="$BUILD_ROOT/package"
PACKAGE_MARKER="$BUILD_ROOT/.onyx-package-generated"
JAR_DIRECTORY="$KOTLIN_BUILD_ROOT/tasks/_desktopApp_executableJarJvm"
JAR_PATH="$JAR_DIRECTORY/desktopApp-jvm-executable.jar"
APP_PATH="$PACKAGE_DEST/Onyx.app"

fail() {
    printf 'Error: %s\n' "$1" >&2
    exit 1
}

[[ "$(uname -s)" == "Darwin" ]] || fail "This package script requires macOS."
command -v jpackage >/dev/null 2>&1 || fail "jpackage is not available on PATH."

bash "$PROJECT_ROOT/tools/build-desktop-macos-media.sh"
"$PROJECT_ROOT/kotlin" package \
    --project-dir="$PROJECT_ROOT" \
    -m desktopApp \
    --format=executable-jar \
    --build-dir="$KOTLIN_BUILD_ROOT"
[[ -f "$JAR_PATH" ]] || fail "The desktop executable JAR was not created: $JAR_PATH"

if [[ -e "$APP_PATH" ]]; then
    [[ -f "$PACKAGE_MARKER" ]] || fail "Refusing to overwrite an unrecognized app image: $APP_PATH"
    rm -rf -- "$APP_PATH"
fi
mkdir -p "$PACKAGE_DEST"

jpackage \
    --type app-image \
    --input "$JAR_DIRECTORY" \
    --main-jar "$(basename -- "$JAR_PATH")" \
    --name Onyx \
    --java-options "--enable-native-access=ALL-UNNAMED" \
    --app-content "$BUILD_ROOT/app-content" \
    --dest "$PACKAGE_DEST"

touch "$PACKAGE_MARKER"
printf 'Built the macOS app image at %s\n' "$APP_PATH"