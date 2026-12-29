package com.localcore.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.CalendarContract
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.localcore.app.ui.LocalCoreTheme
import com.localcore.sdk.ChatMessage
import com.localcore.sdk.GenerationOptions
import com.localcore.sdk.LocalCoreClient
import com.localcore.sdk.RewriteTone
import com.localcore.sdk.StreamEvent
import com.localcore.sdk.SummaryStyle
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

enum class WritingToolAction(val label: String) {
    PROOFREAD("Proofread"),
    CONCISE("Concise"),
    PROFESSIONAL("Professional"),
    FRIENDLY("Friendly"),
    SUMMARIZE("Summarize"),
    ACTION_ITEMS("Action items"),
    CALENDAR("Calendar event"),
}

data class ExtractedCalendarEvent(
    val title: String,
    val startMs: Long?,
    val endMs: Long?,
    val location: String,
    val notes: String,
)

object CalendarEventExtractor {
    fun parseIsoToEpochMs(raw: String, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val clean = raw.trim()
        if (clean.isEmpty()) return null
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd'T'HH:mm",
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd HH:mm",
        )
        for (pat in patterns) {
            runCatching {
                val ldt = LocalDateTime.parse(clean.take(pat.length.coerceAtMost(clean.length)), DateTimeFormatter.ofPattern(pat))
                return ldt.atZone(zone).toInstant().toEpochMilli()
            }
        }
        runCatching {
            val ld = LocalDate.parse(clean.take(10), DateTimeFormatter.ISO_LOCAL_DATE)
            return ld.atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
        }
        return null
    }

    fun parseJson(rawJson: String): ExtractedCalendarEvent? {
        val trimmed = rawJson.trim()
        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching {
            val obj = JSONObject(trimmed.substring(start, end + 1))
            val title = obj.optString("title", "").trim()
            if (title.isEmpty()) return null
            val startMs = parseIsoToEpochMs(obj.optString("startIso", ""))
            val endMs = parseIsoToEpochMs(obj.optString("endIso", ""))
                ?: startMs?.let { it + 60 * 60 * 1000L }
            ExtractedCalendarEvent(
                title = title,
                startMs = startMs,
                endMs = endMs,
                location = obj.optString("location", "").trim(),
                notes = obj.optString("notes", "").trim(),
            )
        }.getOrNull()
    }
}

/**
 * Translucent Material You bottom-sheet overlay invoked system-wide via:
 *  - Android text selection toolbar (`ACTION_PROCESS_TEXT` -> "Writing tools")
 *  - Share sheet (`ACTION_SEND` text/plain -> "Summarize & rewrite")
 *
 * Runs 100% on-device via LocalCore's bound `:engine` service (auto-unbinds when dismissed).
 */
class WritingToolsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val incomingText = extractIncomingText(intent).trim()
        val isEditableProcessText = intent?.action == Intent.ACTION_PROCESS_TEXT &&
            !intent.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
        val defaultAction = if (isEditableProcessText || incomingText.length < 220) {
            WritingToolAction.PROOFREAD
        } else {
            WritingToolAction.SUMMARIZE
        }

        if (incomingText.isEmpty()) {
            finish()
            return
        }

        setContent {
            LocalCoreTheme {
                WritingToolsOverlaySheet(
                    sourceText = incomingText,
                    initialAction = defaultAction,
                    canReplaceInPlace = isEditableProcessText,
                    onReplace = { replacement ->
                        val result = Intent().putExtra(Intent.EXTRA_PROCESS_TEXT, replacement)
                        setResult(Activity.RESULT_OK, result)
                        finish()
                    },
                    onDismiss = { finish() },
                )
            }
        }
    }

    private fun extractIncomingText(intent: Intent?): String {
        if (intent == null) return ""
        return when (intent.action) {
            Intent.ACTION_PROCESS_TEXT -> intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString().orEmpty()
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            else -> ""
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WritingToolsOverlaySheet(
    sourceText: String,
    initialAction: WritingToolAction,
    canReplaceInPlace: Boolean,
    onReplace: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val client = remember { LocalCoreClient(context) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var selectedAction by remember { mutableStateOf(initialAction) }
    var isRunning by remember { mutableStateOf(false) }
    var outputText by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf("") }
    var extractedEvent by remember { mutableStateOf<ExtractedCalendarEvent?>(null) }
    var activeJob by remember { mutableStateOf<Job?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            activeJob?.cancel()
            client.disconnect()
        }
    }

    fun runAction(action: WritingToolAction) {
        selectedAction = action
        activeJob?.cancel()
        activeJob = scope.launch {
            isRunning = true
            outputText = ""
            errorText = ""
            extractedEvent = null

            val flow = when (action) {
                WritingToolAction.PROOFREAD -> client.proofread(sourceText)
                WritingToolAction.CONCISE -> client.rewrite(sourceText, RewriteTone.CONCISE)
                WritingToolAction.PROFESSIONAL -> client.rewrite(sourceText, RewriteTone.PROFESSIONAL)
                WritingToolAction.FRIENDLY -> client.rewrite(sourceText, RewriteTone.FRIENDLY)
                WritingToolAction.SUMMARIZE -> client.summarize(sourceText, SummaryStyle.THREE_BULLETS)
                WritingToolAction.ACTION_ITEMS -> client.summarize(sourceText, SummaryStyle.ACTION_ITEMS)
                WritingToolAction.CALENDAR -> {
                    val today = SimpleDateFormat("yyyy-MM-dd (EEEE)", Locale.US).format(Date())
                    val prompt = listOf(
                        ChatMessage(
                            "system",
                            "Extract calendar event details from the user's text as strict JSON with keys: " +
                                "title (string), startIso (YYYY-MM-DDTHH:MM in 24h local time, or empty), " +
                                "endIso (YYYY-MM-DDTHH:MM or empty), location (string), notes (string). Today is $today.",
                        ),
                        ChatMessage("user", sourceText.take(2000)),
                    )
                    client.generateStream(prompt, GenerationOptions(maxTokens = 200, temperature = 0.1f, jsonGrammar = true))
                }
            }

            val sb = StringBuilder()
            flow.collect { ev ->
                when (ev) {
                    is StreamEvent.Token -> {
                        sb.append(ev.piece)
                        if (action != WritingToolAction.CALENDAR) {
                            outputText = sb.toString().trimStart()
                        }
                    }
                    is StreamEvent.Completed -> {
                        val finalOut = ev.fullText.ifBlank { sb.toString() }.trim()
                        isRunning = false
                        if (action == WritingToolAction.CALENDAR) {
                            val parsed = CalendarEventExtractor.parseJson(finalOut)
                            extractedEvent = parsed
                            outputText = if (parsed != null) {
                                buildString {
                                    appendLine(parsed.title)
                                    if (parsed.startMs != null) {
                                        val fmt = SimpleDateFormat("EEE, MMM d • HH:mm", Locale.US)
                                        appendLine(fmt.format(Date(parsed.startMs)))
                                    }
                                    if (parsed.location.isNotBlank()) appendLine(parsed.location)
                                    if (parsed.notes.isNotBlank()) append(parsed.notes)
                                }.trim()
                            } else {
                                "Couldn't find an event date or title in this text."
                            }
                        } else {
                            outputText = finalOut
                        }
                    }
                    is StreamEvent.Error -> {
                        isRunning = false
                        errorText = ev.message
                    }
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        runAction(initialAction)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Outlined.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text("Writing tools", style = MaterialTheme.typography.titleLarge)
            }

            // Clean 1-tap Action Chips
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.horizontalScroll(rememberScrollState()),
            ) {
                WritingToolAction.entries.forEach { action ->
                    FilterChip(
                        selected = selectedAction == action,
                        onClick = { runAction(action) },
                        label = { Text(action.label) },
                    )
                }
            }

            if (isRunning) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            // Result Surface
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 96.dp, max = 320.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                ) {
                    when {
                        errorText.isNotBlank() -> {
                            Text(
                                text = errorText,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        outputText.isNotBlank() -> {
                            SelectionContainer {
                                Text(
                                    text = outputText,
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                            }
                        }
                        else -> {
                            Text(
                                text = if (isRunning) "Working on your device…" else sourceText,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            // Bottom Action Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val calEv = extractedEvent
                if (selectedAction == WritingToolAction.CALENDAR && calEv != null) {
                    Button(
                        onClick = {
                            val insert = Intent(Intent.ACTION_INSERT).apply {
                                data = CalendarContract.Events.CONTENT_URI
                                putExtra(CalendarContract.Events.TITLE, calEv.title)
                                if (calEv.startMs != null) putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, calEv.startMs)
                                if (calEv.endMs != null) putExtra(CalendarContract.EXTRA_EVENT_END_TIME, calEv.endMs)
                                if (calEv.location.isNotBlank()) putExtra(CalendarContract.Events.EVENT_LOCATION, calEv.location)
                                if (calEv.notes.isNotBlank()) putExtra(CalendarContract.Events.DESCRIPTION, calEv.notes)
                            }
                            runCatching { context.startActivity(insert) }
                                .onFailure { Toast.makeText(context, "No calendar app available", Toast.LENGTH_SHORT).show() }
                            onDismiss()
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Outlined.Event, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Add to calendar")
                    }
                } else if (canReplaceInPlace && outputText.isNotBlank() && !isRunning) {
                    Button(
                        onClick = { onReplace(outputText) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Outlined.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Replace")
                    }
                } else {
                    FilledTonalButton(
                        onClick = {
                            if (outputText.isNotBlank()) {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("LocalCore", outputText))
                                Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                                onDismiss()
                            }
                        },
                        enabled = outputText.isNotBlank() && !isRunning,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Copy")
                    }
                }

                if (canReplaceInPlace || selectedAction == WritingToolAction.CALENDAR) {
                    IconButton(
                        onClick = {
                            if (outputText.isNotBlank()) {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("LocalCore", outputText))
                                Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                            }
                        },
                        enabled = outputText.isNotBlank() && !isRunning,
                    ) {
                        Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy")
                    }
                }

                IconButton(
                    onClick = {
                        if (outputText.isNotBlank()) {
                            val share = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, outputText)
                            }
                            context.startActivity(Intent.createChooser(share, "Share"))
                        }
                    },
                    enabled = outputText.isNotBlank() && !isRunning,
                ) {
                    Icon(Icons.Outlined.Share, contentDescription = "Share")
                }
            }
        }
    }
}
