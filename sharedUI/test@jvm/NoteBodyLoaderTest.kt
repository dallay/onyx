package com.dallay.onyx

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

/**
 * The note body's parser, held to the two promises the pane rests on: it never parses on the thread
 * that composes, and a slow parse of one body can never replace a newer one.
 *
 * The parser is scripted rather than real — a latch inside the fake `parseMarkdown` is what makes
 * "the earlier body finishes last" a case a test can arrange instead of a race it can only hope for.
 */
class NoteBodyLoaderTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())

    @AfterTest
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `a body is parsed away from the thread that asked for it`() {
        val composingThread = Thread.currentThread()
        val parsedOn = AtomicReference<Thread?>(null)
        val loader = NoteBodyLoader(scope) { body ->
            parsedOn.set(Thread.currentThread())
            parseMarkdown(body)
        }

        val work = loader.load("# Title\n\nBody text.\n")
        runBlocking { work.join() }

        assertEquals(parseMarkdown("# Title\n\nBody text.\n"), loader.document)
        // The one rule Obsidian pays a worker and a 32 KB threshold to keep: the frame that opens a
        // note does not parse it.
        assertTrue(parsedOn.get() != null, "the body was never parsed")
        assertNotSame(composingThread, parsedOn.get(), "the body was parsed on the composing thread")
    }

    @Test
    fun `a slow parse of an earlier body never replaces the one asked for later`() {
        // One thread for the parses, so the ordering is the test's to arrange: the first body holds
        // the thread until the second has been asked for.
        val executor = Executors.newFixedThreadPool(1)
        try {
            val firstEntered = CountDownLatch(1)
            val releaseFirst = CountDownLatch(1)
            val parsed = java.util.Collections.synchronizedList(mutableListOf<String>())
            val loader = NoteBodyLoader(scope, executor.asCoroutineDispatcher()) { body ->
                parsed += body
                if (body.startsWith("First")) {
                    firstEntered.countDown()
                    releaseFirst.await(10, TimeUnit.SECONDS)
                }
                parseMarkdown(body)
            }

            val first = loader.load("First body\n")
            assertTrue(firstEntered.await(10, TimeUnit.SECONDS), "the first body never started parsing")
            val second = loader.load("Second body\n")
            releaseFirst.countDown()
            runBlocking { second.join() }

            // Both were parsed — a cancelled parse is not interrupted mid-string — and the document
            // on screen is the one the user asked for last, not the one that finished last.
            assertEquals(listOf("First body\n", "Second body\n"), parsed.toList())
            assertEquals(parseMarkdown("Second body\n"), loader.document)
            assertTrue(first.isCancelled, "the earlier parse should have been cancelled")
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `the previous document stays published while the next body parses`() {
        val secondEntered = CountDownLatch(1)
        val releaseSecond = CountDownLatch(1)
        val loader = NoteBodyLoader(scope) { body ->
            if (body.startsWith("Second")) {
                secondEntered.countDown()
                releaseSecond.await(10, TimeUnit.SECONDS)
            }
            parseMarkdown(body)
        }
        val first = loader.load("First body\n")
        runBlocking { first.join() }
        val firstDocument = loader.document
        assertEquals(parseMarkdown("First body\n"), firstDocument)

        val second = loader.load("Second body\n")
        assertTrue(secondEntered.await(10, TimeUnit.SECONDS), "the second body never started parsing")

        // A body that is still parsing changes nothing on screen: the pane keeps drawing the last
        // document it had instead of emptying itself.
        assertEquals(firstDocument, loader.document)

        releaseSecond.countDown()
        runBlocking { second.join() }
        assertEquals(parseMarkdown("Second body\n"), loader.document)
    }

    @Test
    fun `the first body of a note is a placeholder rather than an empty note`() {
        val loader = NoteBodyLoader(scope)

        assertEquals(null, loader.document)

        val work = loader.load("Some body\n")
        runBlocking { work.join() }

        assertEquals(parseMarkdown("Some body\n"), loader.document)
    }
}
