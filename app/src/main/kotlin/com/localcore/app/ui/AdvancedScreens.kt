package com.localcore.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.localcore.app.security.UsageEvent
import com.localcore.sdk.RewriteTone
import com.localcore.sdk.SummaryStyle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(
    state: LocalCoreUiState,
    vm: LocalCoreViewModel,
    onBack: () -> Unit,
) {
    LaunchedEffect(Unit) {
        vm.refreshEngineTelemetry()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Engine diagnostics") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { vm.refreshEngineTelemetry() }) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Refresh")
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                AdvancedCard(title = "Runtime status") {
                    DiagnosticRow("Service", if (state.telemetry.connected) "Connected (:engine)" else "Idle")
                    DiagnosticRow("Compute backend", state.telemetry.cpuBackend)
                    if (state.telemetry.kleidiaiStatus.isNotEmpty()) {
                        DiagnosticRow("KleidiAI kernels", state.telemetry.kleidiaiStatus)
                    }
                    if (state.telemetry.pinnedCores.isNotEmpty()) {
                        DiagnosticRow("Pinned cores", state.telemetry.pinnedCores)
                    }
                    DiagnosticRow("Process memory (RSS)", "${state.telemetry.rssMb} MB")
                    DiagnosticRow("CPU cores", "${state.telemetry.cores}")
                    DiagnosticRow(
                        "CPU extensions",
                        state.telemetry.isa.joinToString(", ").ifEmpty { "Unavailable" },
                    )
                    DiagnosticRow(
                        "Loaded runtimes",
                        buildList {
                            if (state.telemetry.llmLoaded) add("Text")
                            if (state.telemetry.visionLoaded) add("Vision")
                            if (state.telemetry.embedLoaded) add("Embeddings")
                            if (state.telemetry.asrLoaded) add("Speech")
                            if (state.telemetry.vadLoaded) add("VAD")
                        }.joinToString(", ").ifEmpty { "None" },
                    )
                }
            }

            item {
                AdvancedCard(title = "Performance benchmark") {
                    Text(
                        text = "Measures prompt processing (prefill) and token generation (decode) speed using your active text model.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = { vm.runBenchmark() },
                        enabled = !state.isBenchmarking,
                    ) {
                        Icon(Icons.Outlined.Speed, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (state.isBenchmarking) "Running benchmark…" else "Run speed benchmark")
                    }
                    if (state.benchmarkResult.isNotEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = state.benchmarkResult,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RuntimeTuningScreen(
    state: LocalCoreUiState,
    vm: LocalCoreViewModel,
    onBack: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Runtime tuning") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                AdvancedCard(title = "Compute") {
                    Text(
                        text = "CPU threads: ${state.settings.threads}",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = "Higher thread counts improve prompt speed; 4–5 threads is typically optimal on flagship big cores.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Slider(
                        value = state.settings.threads.toFloat(),
                        onValueChange = { v -> vm.updateSettings { it.copy(threads = v.roundToInt().coerceIn(1, 7)) } },
                        valueRange = 1f..7f,
                        steps = 5,
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Pin to performance cores", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "Restricts inference threads to the highest-frequency CPU cores.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Switch(
                            checked = state.settings.pinBigCores,
                            onCheckedChange = { on -> vm.updateSettings { it.copy(pinBigCores = on) } },
                        )
                    }
                }
            }

            item {
                AdvancedCard(title = "Context & cache") {
                    Text("Context window", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Maximum conversation and document tokens kept in memory (4096 recommended).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(2048, 4096, 8192).forEach { ctx ->
                            FilterChip(
                                selected = state.settings.contextLength == ctx,
                                onClick = { vm.updateSettings { it.copy(contextLength = ctx) } },
                                label = { Text("$ctx") },
                            )
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Quantized KV cache (Q8_0)", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "Reduces memory usage by roughly half with minimal impact on quality.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Switch(
                            checked = state.settings.quantizedKvCache,
                            onCheckedChange = { on -> vm.updateSettings { it.copy(quantizedKvCache = on) } },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaygroundScreen(
    state: LocalCoreUiState,
    vm: LocalCoreViewModel,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var inputText by rememberSaveable {
        mutableStateOf("LocalCore runs text, vision, search, and speech models privately on your device.")
    }
    var secondEmbedText by rememberSaveable {
        mutableStateOf("On-device AI hub for private recorder, journal, and notebook apps.")
    }
    var targetLang by rememberSaveable { mutableStateOf("Spanish") }
    var visionPrompt by rememberSaveable { mutableStateOf("Describe this image and transcribe any visible text.") }
    var selectedImageUri by remember { mutableStateOf<Uri?>(null) }
    var summaryStyle by remember { mutableStateOf(SummaryStyle.THREE_BULLETS) }
    var rewriteTone by remember { mutableStateOf(RewriteTone.CONCISE) }
    var jsonGrammar by rememberSaveable { mutableStateOf(false) }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) selectedImageUri = uri
    }
    val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.transcribeAudioFile(uri)
    }
    val micPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            vm.startMicTranscription()
        } else {
            Toast.makeText(context, "Microphone permission is required", Toast.LENGTH_SHORT).show()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Playground") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                ) {
                    PlaygroundMode.entries.forEach { mode ->
                        FilterChip(
                            selected = state.playgroundMode == mode,
                            onClick = { vm.setPlaygroundMode(mode) },
                            label = { Text(mode.label) },
                        )
                    }
                }
            }

            item {
                AdvancedCard(title = state.playgroundMode.label) {
                    when (state.playgroundMode) {
                        PlaygroundMode.VISION -> {
                            OutlinedTextField(
                                value = visionPrompt,
                                onValueChange = { visionPrompt = it },
                                label = { Text("Prompt") },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(12.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { imagePicker.launch(arrayOf("image/*")) }) {
                                    Icon(Icons.Outlined.Image, null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (selectedImageUri == null) "Pick image" else "Change image")
                                }
                                Button(
                                    onClick = { selectedImageUri?.let { vm.runVisionPlayground(it, visionPrompt) } },
                                    enabled = selectedImageUri != null && !state.isRunningInference,
                                ) {
                                    Text("Describe")
                                }
                            }
                        }

                        PlaygroundMode.SPEECH -> {
                            Text(
                                "Test speech-to-text using your microphone or an audio file.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(12.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        if (state.isRecordingMic) {
                                            vm.stopMicTranscription()
                                        } else {
                                            val granted = ContextCompat.checkSelfPermission(
                                                context,
                                                Manifest.permission.RECORD_AUDIO,
                                            ) == PackageManager.PERMISSION_GRANTED
                                            if (granted) vm.startMicTranscription() else micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        }
                                    },
                                    colors = if (state.isRecordingMic) {
                                        ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                                    } else {
                                        ButtonDefaults.buttonColors()
                                    },
                                ) {
                                    Icon(
                                        if (state.isRecordingMic) Icons.Outlined.Stop else Icons.Outlined.Mic,
                                        null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (state.isRecordingMic) "Stop" else "Record mic")
                                }
                                OutlinedButton(
                                    onClick = { audioPicker.launch(arrayOf("audio/*")) },
                                    enabled = !state.isRecordingMic && !state.isRunningInference,
                                ) {
                                    Icon(Icons.Outlined.AudioFile, null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Audio file")
                                }
                            }
                        }

                        PlaygroundMode.EMBEDDINGS -> {
                            OutlinedTextField(
                                value = inputText,
                                onValueChange = { inputText = it },
                                label = { Text("Text A") },
                                minLines = 2,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = secondEmbedText,
                                onValueChange = { secondEmbedText = it },
                                label = { Text("Text B") },
                                minLines = 2,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(12.dp))
                            Button(
                                onClick = { vm.runEmbeddingsPlayground(inputText, secondEmbedText) },
                                enabled = !state.isRunningInference,
                            ) {
                                Text("Compare similarity")
                            }
                        }

                        else -> {
                            OutlinedTextField(
                                value = inputText,
                                onValueChange = { inputText = it },
                                label = { Text("Input") },
                                minLines = 3,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(10.dp))

                            when (state.playgroundMode) {
                                PlaygroundMode.SUMMARIZE -> {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    ) {
                                        SummaryStyle.entries.forEach { st ->
                                            FilterChip(
                                                selected = summaryStyle == st,
                                                onClick = { summaryStyle = st },
                                                label = { Text(summaryStyleLabel(st)) },
                                            )
                                        }
                                    }
                                }
                                PlaygroundMode.REWRITE -> {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    ) {
                                        RewriteTone.entries.forEach { tone ->
                                            FilterChip(
                                                selected = rewriteTone == tone,
                                                onClick = { rewriteTone = tone },
                                                label = { Text(tone.wireName.replaceFirstChar { it.uppercase() }) },
                                            )
                                        }
                                    }
                                }
                                PlaygroundMode.TRANSLATE -> {
                                    OutlinedTextField(
                                        value = targetLang,
                                        onValueChange = { targetLang = it },
                                        label = { Text("Target language") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                                PlaygroundMode.CHAT -> {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            "Structured JSON output",
                                            style = MaterialTheme.typography.bodyMedium,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Switch(checked = jsonGrammar, onCheckedChange = { jsonGrammar = it })
                                    }
                                }
                                else -> Unit
                            }

                            Spacer(Modifier.height(12.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { vm.runTextPlayground(inputText, summaryStyle, rewriteTone, targetLang, jsonGrammar) },
                                    enabled = !state.isRunningInference,
                                ) {
                                    Icon(Icons.Outlined.PlayArrow, null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Run")
                                }
                                if (state.isRunningInference) {
                                    OutlinedButton(onClick = { vm.cancelInference() }) {
                                        Text("Stop")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (state.outputText.isNotEmpty() || state.lastMetricsText.isNotEmpty()) {
                item {
                    AdvancedCard(title = "Output") {
                        Text(
                            text = state.outputText,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (state.speechSegments.isNotEmpty()) {
                            Spacer(Modifier.height(10.dp))
                            HorizontalDivider()
                            Spacer(Modifier.height(8.dp))
                            state.speechSegments.forEach { seg ->
                                Text(
                                    text = "[${formatTimestamp(seg.startMs)} – ${formatTimestamp(seg.endMs)}] ${seg.text}",
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (state.lastMetricsText.isNotEmpty()) {
                            Spacer(Modifier.height(10.dp))
                            Text(
                                text = state.lastMetricsText,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivityLogScreen(
    state: LocalCoreUiState,
    vm: LocalCoreViewModel,
    onBack: () -> Unit,
) {
    LaunchedEffect(Unit) { vm.refreshAll() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Activity log") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (state.usageAudit.recentEvents.isNotEmpty()) {
                        IconButton(onClick = { vm.clearUsageAudit() }) {
                            Icon(Icons.Outlined.DeleteOutline, contentDescription = "Clear log")
                        }
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    text = "Only request counts, timings, and caller app names are recorded. Prompts, audio, and images are never saved.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (state.usageAudit.recentEvents.isEmpty()) {
                item {
                    AdvancedCard(title = "No recent activity") {
                        Text(
                            text = "When an app uses LocalCore, metadata about each request appears here.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                item {
                    AdvancedCard(title = "Recent requests") {
                        state.usageAudit.recentEvents.forEachIndexed { idx, ev ->
                            if (idx > 0) {
                                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                            }
                            ActivityEventRow(ev)
                        }
                    }
                }
                item {
                    FilledTonalButton(
                        onClick = { vm.clearUsageAudit() },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Clear activity log")
                    }
                }
            }
        }
    }
}

@Composable
private fun ActivityEventRow(ev: UsageEvent) {
    val timeStr = remember(ev.timestampMs) {
        SimpleDateFormat("MMM d, HH:mm:ss", Locale.US).format(Date(ev.timestampMs))
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(ev.appLabel, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                "$timeStr • ${formatTaskName(ev.task)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val metric = when {
            ev.tokensGenerated > 0 -> "${ev.tokensGenerated} tok"
            ev.audioMs > 0 -> "${"%.1f".format(ev.audioMs / 1000.0)}s audio"
            ev.itemCount > 0 -> "${ev.itemCount} items"
            else -> "${ev.computeMs} ms"
        }
        Text(
            text = metric,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun AdvancedCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun DiagnosticRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.42f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(0.58f),
        )
    }
}

private fun summaryStyleLabel(style: SummaryStyle): String = when (style) {
    SummaryStyle.THREE_BULLETS -> "Key points"
    SummaryStyle.ACTION_ITEMS -> "Action items"
    SummaryStyle.PARAGRAPH -> "Paragraph"
    SummaryStyle.ONE_BULLET -> "One-liner"
}

private fun formatTaskName(task: String): String =
    task.replace('_', ' ').replaceFirstChar { it.uppercase() }

private fun formatTimestamp(ms: Long): String {
    val totalSec = ms / 1000L
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return "%02d:%02d".format(min, sec)
}
