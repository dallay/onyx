# Onyx

The [local Rust MVP](engine/README.md) includes a sample Markdown workspace and commands for querying its typed relationships.

## Kotlin Multiplatform project

This project is targeting Android, iOS, Desktop (fast UI development with Compose Hot Reload), built with
the [Kotlin Toolchain](https://kotlin-toolchain.org/latest/).

- [/androidApp](./androidApp) contains the Android application.
- [/desktopApp](./desktopApp) contains the desktop (JVM) application.
- [/iosApp](./iosApp) contains the iOS application.
- [/sharedLogic](./sharedLogic) holds everything the applications share that is not a view: the engine
  client and wire protocol, the Markdown document model, and the body helpers. It has no Compose
  dependency, so it also compiles for Kotlin/Native.
- [/sharedUI](./sharedUI) holds the Compose UI used by the desktop and Android applications. iOS renders
  its own SwiftUI and depends on `sharedLogic` only.

The sibling `src@<platform>` folders (for example `src@jvm`) hold code compiled only for the platform
named in the folder.

The `kotlin` (macOS/Linux) and `kotlin.bat` (Windows) scripts in the project root are self-bootstrapping wrappers for
the Kotlin Toolchain: they download the pinned toolchain version on first use, so no separate installation is required.
Build the whole project with `./kotlin build`.

### Running

Run each module from the command line:

- Android app: `./kotlin run -m androidApp`
- Desktop app: `./kotlin run -m desktopApp`
- iOS app: `./kotlin run -m iosApp`

### Testing

Run the project's tests with `./kotlin test`, or `./kotlin test -m <module>` for a single module.

---

Learn more
about [Kotlin Multiplatform](https://www.jetbrains.com/help/kotlin-multiplatform-dev/get-started.html), [Kotlin Toolchain](https://kotlin-toolchain.org/latest/), [Compose Multiplatform](https://kotlinlang.org/compose-multiplatform/), [Kotlin/Wasm](https://kotl.in/wasm/), [Ktor](https://ktor.io/).
