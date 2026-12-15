package com.dallay.onyx

import java.nio.file.Files
import java.nio.file.Paths
import java.util.Comparator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class DesktopLibVlcRuntimeTest {
    @Test
    fun packagedRuntimeIsLocatedBesideTheAppContentDirectory() {
        val applicationRoot = Paths.get("/Applications/Onyx.app/Contents/app")

        assertEquals(
            Paths.get("/Applications/Onyx.app/Contents/app-content/libvlc"),
            DesktopLibVlcRuntime.appContentRoot(applicationRoot),
        )
    }

    @Test
    fun packagedRuntimeIsLocatedFromTheJpackageLauncherPath() {
        val launcher = Paths.get("/Applications/Onyx.app/Contents/MacOS/Onyx")

        assertEquals(
            Paths.get("/Applications/Onyx.app/Contents/app-content/libvlc"),
            DesktopLibVlcRuntime.packagedRoot(launcher),
        )
    }

    @Test
    fun runtimeIsUnavailableUntilTheLibrariesBridgeAndApprovedPluginsArePresent() {
        val root = Files.createTempDirectory("onyx-libvlc-runtime")
        try {
            val libDirectory = Files.createDirectories(root.resolve("lib"))
            val pluginDirectory = Files.createDirectories(root.resolve("plugins"))
            val nativeDirectory = Files.createDirectories(root.resolve("native"))
            val licenseDirectory = Files.createDirectories(root.resolve("licenses"))
            Files.createFile(libDirectory.resolve("libvlc.dylib"))
            Files.createFile(libDirectory.resolve("libvlccore.dylib"))
            Files.createFile(nativeDirectory.resolve("libonyx_vlc.dylib"))

            assertNull(DesktopLibVlcRuntime.fromRoot(root))

            val videoOutputPlugins = listOf(
                "libswscale_plugin.dylib",
            )
            val audioPipelinePlugins = listOf(
                "libaudio_format_plugin.dylib",
                "libfloat_mixer_plugin.dylib",
            )
            DesktopLibVlcRuntime.requiredPlugins
                .filterNot { it in videoOutputPlugins || it in audioPipelinePlugins }
                .forEach { plugin ->
                    Files.createFile(pluginDirectory.resolve(plugin))
                }

            assertNull(DesktopLibVlcRuntime.fromRoot(root))

            videoOutputPlugins.dropLast(1).forEach { plugin ->
                Files.createFile(pluginDirectory.resolve(plugin))
            }
            assertNull(DesktopLibVlcRuntime.fromRoot(root))

            Files.createFile(pluginDirectory.resolve(videoOutputPlugins.last()))
            assertNull(DesktopLibVlcRuntime.fromRoot(root))

            DesktopLibVlcRuntime.requiredLicenseFiles.forEach { license ->
                Files.createFile(licenseDirectory.resolve(license))
            }

            Files.createFile(pluginDirectory.resolve(audioPipelinePlugins.first()))
            assertNull(DesktopLibVlcRuntime.fromRoot(root))

            Files.createFile(pluginDirectory.resolve(audioPipelinePlugins.last()))
            assertNotNull(DesktopLibVlcRuntime.fromRoot(root))
        } finally {
            Files.walk(root).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }
    }
}