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

/**
 * The screen the iOS host shows: the evidence one in-process engine session produced.
 *
 * [report] is the text the Swift side built from the engine's answers, or the message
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
