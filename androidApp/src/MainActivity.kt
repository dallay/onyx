package com.dallay.onyx

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dallay.onyx.engine.EngineException
import com.dallay.onyx.engine.NativeEngineTransport
import com.dallay.onyx.engine.OnyxClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    EngineProbe(this)
                }
            }
        }
    }
}

@Composable
private fun EngineProbe(activity: ComponentActivity) {
    var report by remember { mutableStateOf("Opening the vault…") }
    LaunchedEffect(Unit) {
        report = withContext(Dispatchers.IO) { runProbe(activity) }
    }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
    ) {
        Text("Onyx · engine over JNI", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(12.dp))
        Text(report, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun runProbe(activity: ComponentActivity): String = try {
    val vault = File(activity.filesDir, "vault")
    copyAssets(activity, "vault", vault)
    NativeEngineTransport(activity.filesDir.absolutePath, "vault").use { transport ->
        OnyxClient(transport).use { client ->
            buildString {
                val check = client.check()
                appendLine("check → ${check.notes} notes, ${check.relationships} relationships")
                val notes = client.list().notes
                appendLine("list → ${notes.size} notes: ${notes.joinToString { it.title }}")
                notes.firstOrNull { it.title == "Bienvenido" }?.let { welcome ->
                    val shown = client.show(welcome.title)
                    appendLine()
                    appendLine("show ${welcome.title} →")
                    appendLine(shown.source.trim().take(320))
                }
                appendLine()
                val backlinks = client.backlinks("Kotlin")
                appendLine("backlinks Kotlin → ${backlinks.backlinks.size}")
                backlinks.backlinks.forEach { appendLine("  ← ${it.source.title} (${it.predicate})") }
            }
        }
    }
} catch (error: EngineException) {
    "engine error: ${error.message}"
} catch (error: Throwable) {
    "unexpected failure: ${error.javaClass.simpleName}: ${error.message}"
}

private fun copyAssets(activity: ComponentActivity, from: String, to: File) {
    if (to.exists()) return
    to.mkdirs()
    for (name in activity.assets.list(from).orEmpty()) {
        activity.assets.open("$from/$name").use { input ->
            File(to, name).outputStream().use { output -> input.copyTo(output) }
        }
    }
}
