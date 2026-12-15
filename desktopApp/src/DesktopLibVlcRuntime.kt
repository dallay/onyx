package com.dallay.onyx

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

internal data class DesktopLibVlcRuntime(
    val root: Path,
    val libraryDirectory: Path,
    val pluginDirectory: Path,
    val bridgeLibrary: Path,
) {
    companion object {
        val requiredPlugins = listOf(
            "libfilesystem_plugin.dylib",
            "libwav_plugin.dylib",
            "libmp4_plugin.dylib",
            "liblpcm_plugin.dylib",
            "libauhal_plugin.dylib",
            "libavcodec_plugin.dylib",
            "libswscale_plugin.dylib",
            "libaudio_format_plugin.dylib",
            "libfloat_mixer_plugin.dylib",
            "libvmem_plugin.dylib",
        )
        val requiredLicenseFiles = listOf(
            "COPYING.LGPL-2.1.txt",
            "THIRD_PARTY_NOTICES.md",
        )

        fun discover(): DesktopLibVlcRuntime? {
            if (!System.getProperty("os.name").orEmpty().startsWith("Mac", ignoreCase = true)) {
                return null
            }

            val configuredRoot = System.getenv("ONYX_LIBVLC_DIR")?.takeIf(String::isNotBlank)
            if (configuredRoot != null) return fromRoot(Paths.get(configuredRoot))

            val packagedLauncher = System.getProperty("jpackage.app-path")?.takeIf(String::isNotBlank)
            if (packagedLauncher != null) {
                val packagedRoot = packagedRoot(Paths.get(packagedLauncher)) ?: return null
                return fromRoot(packagedRoot)
            }

            val applicationContentRoot = runCatching {
                val location = Paths.get(
                    DesktopLibVlcRuntime::class.java.protectionDomain.codeSource.location.toURI(),
                )
                val applicationRoot = if (Files.isDirectory(location)) {
                    location
                } else {
                    location.parent ?: return@runCatching null
                }
                appContentRoot(applicationRoot)
            }.getOrNull()

            applicationContentRoot?.let { fromRoot(it)?.let { runtime -> return runtime } }

            val developmentRoot = Paths.get(System.getProperty("user.dir"))
                .resolve("build/desktop-macos/app-content/libvlc")
            return fromRoot(developmentRoot)
        }

        fun appContentRoot(applicationRoot: Path): Path? =
            applicationRoot.parent?.resolve("app-content/libvlc")

        fun packagedRoot(launcher: Path): Path? =
            launcher.toAbsolutePath().normalize().parent?.parent?.resolve("app-content/libvlc")

        fun fromRoot(root: Path): DesktopLibVlcRuntime? {
            val normalizedRoot = root.toAbsolutePath().normalize()
            val libraryDirectory = normalizedRoot.resolve("lib")
            val pluginDirectory = normalizedRoot.resolve("plugins")
            val bridgeLibrary = normalizedRoot.resolve("native/libonyx_vlc.dylib")
            val licenseDirectory = normalizedRoot.resolve("licenses")
            val requiredLibraries = listOf("libvlc.dylib", "libvlccore.dylib")

            if (requiredLibraries.any { !Files.isRegularFile(libraryDirectory.resolve(it)) }) return null
            if (!Files.isRegularFile(bridgeLibrary)) return null
            if (requiredPlugins.any { !Files.isRegularFile(pluginDirectory.resolve(it)) }) return null
            if (requiredLicenseFiles.any { !Files.isRegularFile(licenseDirectory.resolve(it)) }) return null

            return DesktopLibVlcRuntime(
                root = normalizedRoot,
                libraryDirectory = libraryDirectory,
                pluginDirectory = pluginDirectory,
                bridgeLibrary = bridgeLibrary,
            )
        }
    }
}