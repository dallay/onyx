package com.dallay.onyx

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeContentPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ComposeUIViewController
import com.dallay.onyx.engine.EngineException
import com.dallay.onyx.engine.EngineTransport
import com.dallay.onyx.engine.OnyxClient

/**
 * The screen the iOS host shows: the evidence one in-process engine session produced.
 *
 * [report] is the text [engineReport] built from the engine's answers, or the message
 * explaining why it could not build any. The UI never decides what the engine said, so it
 * can never hide a failure behind an empty screen.
 */
fun ViewController(report: String) = ComposeUIViewController {
    MaterialTheme {
        Surface(modifier = Modifier.fillMaxSize()) {
            EngineProbe(report)
        }
    }
}

@Composable
private fun EngineProbe(report: String) {
    Column(
        Modifier
            .fillMaxSize()
            .safeContentPadding()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
    ) {
        Text("Onyx · engine over the C ABI", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(12.dp))
        Text(report, style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * Runs one session over the shared [OnyxClient] and returns the text the screen shows.
 *
 * Only the transport is Swift: [transport] carries the C session, and every request id, `ok`
 * flag, JSON decode and payload type comes from the shared module the Android and desktop hosts
 * use, so the three cannot drift. Never throws: an engine that cannot open the vault answers
 * `ok: false` through the protocol, and that text is the report instead of an empty screen.
 */
fun engineReport(transport: EngineTransport, vault: String): String {
    val client = OnyxClient(transport)
    return try {
        report(client, vault)
    } catch (error: EngineException) {
        "engine error: ${error.message}"
    } catch (error: Throwable) {
        "unexpected failure: ${error.message}"
    } finally {
        client.close()
    }
}

private fun report(client: OnyxClient, vault: String): String {
    val lines = mutableListOf<String>()

    val check = client.check()
    lines += "check → ${check.notes} notes, ${check.relationships} relationships"

    val notes = client.list().notes
    lines += "list → ${notes.size} notes: ${notes.joinToString(", ") { it.title }}"

    val welcome = notes.firstOrNull { it.title == "Bienvenido" }
    if (welcome != null) {
        val shown = client.show(welcome.title)
        lines += ""
        lines += "show ${welcome.title} →"
        lines += shown.source.trim().take(320)
    }

    lines += ""
    val backlinks = client.backlinks("Kotlin")
    lines += "backlinks Kotlin → ${backlinks.backlinks.size}"
    for (backlink in backlinks.backlinks) {
        lines += "  ← ${backlink.source.title} (${backlink.predicate})"
    }

    if (check.warnings.isNotEmpty()) {
        lines += ""
        lines += "warnings → ${check.warnings.size}"
        for (warning in check.warnings) {
            lines += "  ! $warning"
        }
    }

    lines += ""
    lines += "vault: $vault"
    return lines.joinToString("\n")
}
