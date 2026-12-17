package com.dallay.onyx.engine

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The failures the shared surface declares, which is what lets a Kotlin exception reach a Swift host
 * as a catchable error instead of terminating the process.
 *
 * Kotlin/Native only turns a thrown exception into a Swift error when the function carries
 * `@Throws`; without it the exception crosses the Objective-C boundary and kills the app. On the
 * JVM the annotation survives as the method's `throws` clause, so the declaration is readable here:
 * an annotation dropped from the transport or from a client command fails this test instead of
 * being discovered by a crash report on a phone.
 */
class ThrowingSurfaceJvmTest {
    @Test
    fun `the transport interface declares the failure exchange raises`() {
        val exchange = EngineTransport::class.java.getMethod("exchange", String::class.java)

        assertEquals(
            listOf(EngineTransportException::class.java),
            exchange.exceptionTypes.toList(),
            "EngineTransport.exchange must declare EngineTransportException",
        )
    }

    @Test
    fun `every public client query and command declares the engine failure as typed`() {
        // The `$default` bridges the compiler adds for the optional parameters are not part of the
        // surface a host sees: only the declared methods are.
        val methods = OnyxClient::class.java.methods
            .filter {
                it.declaringClass == OnyxClient::class.java &&
                    it.name != "close" &&
                    !it.isSynthetic &&
                    !it.name.endsWith("\$default")
            }

        // Pinned so a new query cannot be added to the iOS surface without declaring its failure.
        assertEquals(CLIENT_SURFACE, methods.map { it.name }.toSet())

        methods.forEach { method ->
            assertEquals(
                listOf(EngineException::class.java),
                method.exceptionTypes.toList(),
                "OnyxClient.${method.name} must declare EngineException",
            )
        }
    }

    private companion object {
        /** Every public method of the client a caller can throw from: the whole command surface. */
        val CLIENT_SURFACE = setOf(
            "check",
            "list",
            "search",
            "globalSearch",
            "show",
            "setBody",
            "setTextProperty",
            "setBooleanProperty",
            "setStarred",
            "setProperty",
            "setProperties",
            "removeProperty",
            "create",
            "createZettel",
            "rename",
            "delete",
            "tree",
            "templatesConfig",
            "setTemplatesConfig",
            "templates",
            "readTemplate",
            "dailyNotesConfig",
            "setDailyNotesConfig",
            "zkPrefixerConfig",
            "setZkPrefixerConfig",
            "dailyNote",
            "newNote",
            "newFolder",
            "importMarkdown",
            "move",
            "trash",
            "graph",
            "graphQuery",
            "localGraph",
            "backlinks",
            "unlinkedMentions",
            "shared",
            "snapshots",
            "restoreSnapshot",
        )
    }
}
