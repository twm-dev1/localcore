package com.localcore.app.ui

import android.annotation.SuppressLint
import android.app.Application
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.localcore.app.models.AsrFormat
import com.localcore.app.models.CatalogModel
import com.localcore.app.models.EngineSettings
import com.localcore.app.models.InstalledModel
import com.localcore.app.models.ModelCatalog
import com.localcore.app.models.ModelManager
import com.localcore.app.models.ModelRole
import com.localcore.app.security.AccessControlManager
import com.localcore.app.security.ClientAppPolicy
import com.localcore.app.security.UsageAuditManager
import com.localcore.app.security.UsageAuditSnapshot
import com.localcore.sdk.Capability
import com.localcore.sdk.ChatMessage
import com.localcore.sdk.GenerationMetrics
import com.localcore.sdk.GenerationOptions
import com.localcore.sdk.LocalCoreClient
import com.localcore.sdk.RewriteTone
import com.localcore.sdk.StreamEvent
import com.localcore.sdk.SummaryStyle
import com.localcore.sdk.TranscriptionEvent
import com.localcore.sdk.TranscriptionSegment
import com.localcore.sdk.VectorMath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

enum class PlaygroundMode(val label: String) {
    CHAT("Chat"),
    SUMMARIZE("Summarize"),
    REWRITE("Rewrite"),
    PROOFREAD("Proofread"),
    TRANSLATE("Translate"),
    VISION("Vision"),
    SPEECH("Speech"),
    EMBEDDINGS("Embed"),
}

data class DownloadProgress(
    val modelId: String,
    val fraction: Float,
    val status: String,
)

data class EngineTelemetry(
    val connected: Boolean = false,
    val rssMb: Long = 0L,
    val cores: Int = 0,
    val cpuBackend: String = "ARMv9 KleidiAI",
    val kleidiaiStatus: String = "",
    val pinnedCores: String = "",
    val isa: List<String> = emptyList(),
    val llmLoaded: Boolean = false,
    val visionLoaded: Boolean = false,
    val embedLoaded: Boolean = false,
    val asrLoaded: Boolean = false,
    val vadLoaded: Boolean = false,
)

data class LocalCoreUiState(
    val catalog: List<CatalogModel> = ModelCatalog.entries,
    val installed: List<InstalledModel> = emptyList(),
    val activeByRole: Map<ModelRole, String> = emptyMap(),
    val totalDiskBytes: Long = 0L,
    val activeDownloads: Map<String, DownloadProgress> = emptyMap(),
    val lastBannerMessage: String = "",
    val settings: EngineSettings = EngineSettings(),
    val telemetry: EngineTelemetry = EngineTelemetry(),
    val selfCertFingerprint: String = "",
    val clientPolicies: List<ClientAppPolicy> = emptyList(),
    val usageAudit: UsageAuditSnapshot = UsageAuditSnapshot(),
    // Playground state
    val playgroundMode: PlaygroundMode = PlaygroundMode.CHAT,
    val isRunningInference: Boolean = false,
    val outputText: String = "",
    val lastMetricsText: String = "",
    val speechSegments: List<TranscriptionSegment> = emptyList(),
    val isRecordingMic: Boolean = false,
    val benchmarkResult: String = "",
    val isBenchmarking: Boolean = false,
) {
    fun activeModel(role: ModelRole): InstalledModel? {
        val id = activeByRole[role]
        return installed.firstOrNull { it.id == id } ?: installed.firstOrNull { it.role == role }
    }
}

class LocalCoreViewModel(application: Application) : AndroidViewModel(application) {
    private val client = LocalCoreClient(application)
    private val _state = MutableStateFlow(LocalCoreUiState())
    val state: StateFlow<LocalCoreUiState> = _state.asStateFlow()

    private var inferenceJob: Job? = null
    private var micJob: Job? = null
    private var liveSessionId: String? = null

    init {
        refreshAll()
    }

    fun refreshAll() {
        val ctx = getApplication<Application>()
        val reg = ModelManager.loadRegistry(ctx)
        val settings = ModelManager.loadSettings(ctx)
        val policies = AccessControlManager.listPolicies(ctx)
        val audit = UsageAuditManager.loadSnapshot(ctx)
        val certHex = AccessControlManager.getSelfCertSha256(ctx).orEmpty()
        _state.update {
            it.copy(
                installed = reg.installed,
                activeByRole = reg.activeByRole,
                totalDiskBytes = reg.totalDiskBytes,
                settings = settings,
                clientPolicies = policies,
                usageAudit = audit,
                selfCertFingerprint = if (certHex.isNotEmpty()) AccessControlManager.formatFingerprint(certHex) else "Unavailable",
            )
        }
        refreshEngineTelemetry()
    }

    fun refreshEngineTelemetry() {
        viewModelScope.launch {
            runCatching { client.getCapabilitiesJson() }.onSuccess { js ->
                val hw = js.optJSONObject("hardware") ?: JSONObject()
                val isaArr = hw.optJSONArray("isa")
                val isaList = buildList {
                    if (isaArr != null) {
                        for (i in 0 until isaArr.length()) add(isaArr.getString(i))
                    }
                }
                _state.update {
                    it.copy(
                        telemetry = EngineTelemetry(
                            connected = true,
                            rssMb = hw.optLong("rssMb", 0L),
                            cores = hw.optInt("cores", 0),
                            cpuBackend = hw.optString("cpuBackend", "ARMv9 KleidiAI"),
                            kleidiaiStatus = hw.optString("kleidiaiStatus", ""),
                            pinnedCores = hw.optString("pinnedCores", ""),
                            isa = isaList,
                            llmLoaded = hw.optBoolean("llmLoaded", false),
                            visionLoaded = hw.optBoolean("visionLoaded", false),
                            embedLoaded = hw.optBoolean("embedLoaded", false),
                            asrLoaded = js.optBoolean("asrLoaded", false),
                            vadLoaded = js.optBoolean("vadLoaded", false),
                        ),
                    )
                }
            }.onFailure {
                _state.update { st -> st.copy(telemetry = st.telemetry.copy(connected = false)) }
            }
        }
    }

    fun downloadCatalogModel(entry: CatalogModel) {
        if (entry.id in _state.value.activeDownloads) return
        viewModelScope.launch {
            _state.update {
                it.copy(
                    activeDownloads = it.activeDownloads + (entry.id to DownloadProgress(entry.id, 0f, "Starting…")),
                    lastBannerMessage = "",
                )
            }
            val result = withContext(Dispatchers.IO) {
                ModelManager.downloadCatalogModel(getApplication(), entry) { frac, status ->
                    _state.update {
                        it.copy(
                            activeDownloads = it.activeDownloads + (entry.id to DownloadProgress(entry.id, frac, status)),
                        )
                    }
                }
            }
            _state.update { it.copy(activeDownloads = it.activeDownloads - entry.id) }
            result.onSuccess {
                _state.update { st -> st.copy(lastBannerMessage = "Installed ${entry.displayTitle}") }
                refreshAll()
            }.onFailure { e ->
                _state.update { st -> st.copy(lastBannerMessage = "Couldn't download ${entry.displayTitle}: ${e.message}") }
            }
        }
    }

    fun importLocalModel(uri: Uri, role: ModelRole, asrFormat: AsrFormat = AsrFormat.NONE) {
        viewModelScope.launch {
            _state.update { it.copy(lastBannerMessage = "Importing local ${role.displayName}…") }
            val result = withContext(Dispatchers.IO) {
                ModelManager.importLocalFile(getApplication(), uri, role, asrFormat)
            }
            result.onSuccess { m ->
                _state.update { it.copy(lastBannerMessage = "Imported ${m.name} (${ModelManager.formatSize(m.sizeBytes)})") }
                refreshAll()
            }.onFailure { e ->
                _state.update { it.copy(lastBannerMessage = "Import failed: ${e.message}") }
            }
        }
    }

    fun activateModel(role: ModelRole, modelId: String) {
        ModelManager.setActiveModel(getApplication(), role, modelId)
        refreshAll()
    }

    fun deleteModel(modelId: String) {
        viewModelScope.launch {
            runCatching { client.unloadModels() }
            withContext(Dispatchers.IO) { ModelManager.deleteModel(getApplication(), modelId) }
            refreshAll()
        }
    }

    fun unloadAllModels() {
        viewModelScope.launch {
            runCatching { client.unloadModels() }
            _state.update { it.copy(lastBannerMessage = "Memory freed") }
            refreshEngineTelemetry()
        }
    }

    fun clearBannerMessage() {
        _state.update { it.copy(lastBannerMessage = "") }
    }

    fun updateSettings(transform: (EngineSettings) -> EngineSettings) {
        val next = transform(_state.value.settings)
        ModelManager.saveSettings(getApplication(), next)
        _state.update { it.copy(settings = next) }
        refreshEngineTelemetry()
    }

    fun approveClientApp(packageName: String) {
        AccessControlManager.approveApp(getApplication(), packageName)
        refreshAll()
    }

    fun toggleClientCapability(packageName: String, capability: Capability) {
        AccessControlManager.toggleCapability(getApplication(), packageName, capability)
        refreshAll()
    }

    fun removeClientApp(packageName: String) {
        AccessControlManager.removeApp(getApplication(), packageName)
        refreshAll()
    }

    fun clearUsageAudit() {
        UsageAuditManager.clear(getApplication())
        refreshAll()
    }

    fun setPlaygroundMode(mode: PlaygroundMode) {
        _state.update { it.copy(playgroundMode = mode) }
    }

    fun cancelInference() {
        inferenceJob?.cancel()
        inferenceJob = null
        viewModelScope.launch { runCatching { client.cancelRequest("") } }
        _state.update { it.copy(isRunningInference = false) }
    }

    fun runTextPlayground(
        input: String,
        summaryStyle: SummaryStyle,
        rewriteTone: RewriteTone,
        targetLanguage: String,
        jsonGrammar: Boolean,
    ) {
        if (input.isBlank()) return
        inferenceJob?.cancel()
        val mode = _state.value.playgroundMode
        val opts = GenerationOptions(maxTokens = 384, temperature = 0.35f, jsonGrammar = jsonGrammar)

        val flow = when (mode) {
            PlaygroundMode.CHAT -> client.generateStream(
                listOf(
                    ChatMessage("system", "You are LocalCore, a concise, helpful on-device AI assistant."),
                    ChatMessage("user", input),
                ),
                opts,
            )
            PlaygroundMode.SUMMARIZE -> client.summarize(input, summaryStyle, opts)
            PlaygroundMode.REWRITE -> client.rewrite(input, rewriteTone, opts)
            PlaygroundMode.PROOFREAD -> client.proofread(input, opts.copy(temperature = 0.15f))
            PlaygroundMode.TRANSLATE -> client.translate(input, targetLanguage = targetLanguage, options = opts.copy(temperature = 0.2f))
            else -> return
        }

        collectStream(flow)
    }

    fun runVisionPlayground(imageUri: Uri, prompt: String) {
        inferenceJob?.cancel()
        collectStream(client.describeImage(imageUri, prompt))
    }

    private fun collectStream(flow: kotlinx.coroutines.flow.Flow<StreamEvent>) {
        inferenceJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    isRunningInference = true,
                    outputText = "",
                    lastMetricsText = "Loading model / running inference…",
                )
            }
            val sb = StringBuilder()
            flow.collect { ev ->
                when (ev) {
                    is StreamEvent.Token -> {
                        sb.append(ev.piece)
                        _state.update { it.copy(outputText = sb.toString()) }
                    }
                    is StreamEvent.Completed -> {
                        _state.update {
                            it.copy(
                                isRunningInference = false,
                                outputText = ev.fullText.ifEmpty { sb.toString() },
                                lastMetricsText = formatMetrics(ev.metrics),
                            )
                        }
                        refreshEngineTelemetry()
                    }
                    is StreamEvent.Error -> {
                        _state.update {
                            it.copy(
                                isRunningInference = false,
                                outputText = "Error (${ev.code}): ${ev.message}",
                                lastMetricsText = "",
                            )
                        }
                    }
                }
            }
        }
    }

    fun runEmbeddingsPlayground(textA: String, textB: String) {
        if (textA.isBlank() || textB.isBlank()) return
        inferenceJob?.cancel()
        inferenceJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    isRunningInference = true,
                    outputText = "Computing 2 normalized embeddings…",
                    lastMetricsText = "",
                )
            }
            val res = runCatching { client.embedTexts(listOf(textA, textB)) }.getOrElse { e ->
                _state.update { it.copy(isRunningInference = false, outputText = "Error: ${e.message}") }
                return@launch
            }
            if (!res.ok || res.vectors.size < 2) {
                _state.update { it.copy(isRunningInference = false, outputText = "Error: ${res.error ?: "Failed"}") }
            } else {
                val sim = VectorMath.cosineSimilarity(res.vectors[0], res.vectors[1])
                val previewA = res.vectors[0].take(6).joinToString(", ") { "%.3f".format(it) }
                _state.update {
                    it.copy(
                        isRunningInference = false,
                        outputText = "Cosine Similarity: ${"%.4f".format(sim)}\nDimensions: ${res.dimensions}\nVector A[0..5]: [$previewA, …]",
                        lastMetricsText = "Embedded 2 texts in ${res.durationMs} ms",
                    )
                }
            }
            refreshEngineTelemetry()
        }
    }

    fun transcribeAudioFile(uri: Uri) {
        inferenceJob?.cancel()
        inferenceJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    isRunningInference = true,
                    outputText = "Transcribing audio offline…",
                    speechSegments = emptyList(),
                    lastMetricsText = "",
                )
            }
            val segs = mutableListOf<TranscriptionSegment>()
            client.transcribeAudioUri(uri, useVad = true).collect { ev ->
                when (ev) {
                    is TranscriptionEvent.Partial -> _state.update { it.copy(outputText = ev.text) }
                    is TranscriptionEvent.Segment -> {
                        segs += ev.segment
                        _state.update { it.copy(speechSegments = segs.toList(), outputText = segs.joinToString(" ") { s -> s.text }) }
                    }
                    is TranscriptionEvent.Completed -> {
                        _state.update {
                            it.copy(
                                isRunningInference = false,
                                outputText = ev.fullText.ifEmpty { "(No speech detected)" },
                                speechSegments = ev.segments,
                                lastMetricsText = "Audio ${"%.1f".format(ev.audioDurationMs / 1000.0)}s transcribed in ${ev.durationMs} ms",
                            )
                        }
                        refreshEngineTelemetry()
                    }
                    is TranscriptionEvent.Error -> {
                        _state.update {
                            it.copy(
                                isRunningInference = false,
                                outputText = "Error (${ev.code}): ${ev.message}",
                            )
                        }
                    }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun startMicTranscription() {
        if (_state.value.isRecordingMic) return
        micJob?.cancel()
        micJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    isRecordingMic = true,
                    outputText = "Listening… speak now",
                    speechSegments = emptyList(),
                    lastMetricsText = "Live offline ASR session active",
                )
            }
            val sessionId = runCatching {
                client.startLiveTranscription(
                    onPartial = { txt -> _state.update { it.copy(outputText = txt) } },
                    onSegment = { seg -> _state.update { it.copy(speechSegments = it.speechSegments + seg) } },
                    onCompleted = { full, segs, ms ->
                        _state.update {
                            it.copy(
                                isRecordingMic = false,
                                outputText = full.ifEmpty { "(No speech detected)" },
                                speechSegments = segs,
                                lastMetricsText = "Finalized offline in $ms ms",
                            )
                        }
                        refreshEngineTelemetry()
                    },
                    onError = { code, msg ->
                        _state.update {
                            it.copy(isRecordingMic = false, outputText = "Error ($code): $msg")
                        }
                    },
                )
            }.getOrElse { e ->
                _state.update { it.copy(isRecordingMic = false, outputText = "Could not start live ASR: ${e.message}") }
                return@launch
            }
            liveSessionId = sessionId

            withContext(Dispatchers.IO) {
                val sampleRate = 16_000
                val minBuf = AudioRecord.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                ).coerceAtLeast(sampleRate / 2)
                val recorder = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2,
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    _state.update { it.copy(isRecordingMic = false, outputText = "AudioRecord failed to initialize") }
                    return@withContext
                }
                val chunk = ShortArray(4096)
                try {
                    recorder.startRecording()
                    while (isActive && _state.value.isRecordingMic) {
                        val read = recorder.read(chunk, 0, chunk.size)
                        if (read > 0) {
                            val slice = if (read == chunk.size) chunk.copyOf() else chunk.copyOf(read)
                            client.feedLiveAudio(sessionId, slice, sampleRate)
                        }
                    }
                } finally {
                    runCatching { recorder.stop() }
                    runCatching { recorder.release() }
                }
            }
        }
    }

    fun stopMicTranscription() {
        val sid = liveSessionId
        liveSessionId = null
        _state.update { it.copy(isRecordingMic = false, lastMetricsText = "Finalizing transcript…") }
        micJob?.cancel()
        micJob = null
        if (sid != null) {
            viewModelScope.launch { client.finishLiveTranscription(sid) }
        }
    }

    fun runBenchmark() {
        if (_state.value.isBenchmarking) return
        viewModelScope.launch {
            _state.update { it.copy(isBenchmarking = true, benchmarkResult = "Running 128-token prefill + 64-token decode benchmark…") }
            val prompt = "Explain in clear, concise engineering terms how ARMv9 memory tagging (MTE) and hardware-backed StrongBox keys improve mobile security. Keep your answer focused."
            var finalMetrics: GenerationMetrics? = null
            var errMsg: String? = null
            client.generateStream(
                listOf(ChatMessage("user", prompt)),
                GenerationOptions(maxTokens = 64, temperature = 0.0f),
            ).collect { ev ->
                when (ev) {
                    is StreamEvent.Token -> Unit
                    is StreamEvent.Completed -> finalMetrics = ev.metrics
                    is StreamEvent.Error -> errMsg = ev.message
                }
            }
            val summary = when {
                errMsg != null -> "Benchmark failed: $errMsg"
                finalMetrics != null -> {
                    val m = finalMetrics!!
                    "Prefill: ${"%.1f".format(m.prefillTokPerSec)} tok/s (${m.promptTokens} tok / ${m.prefillMs} ms)\n" +
                        "Decode:  ${"%.1f".format(m.decodeTokPerSec)} tok/s (${m.generatedTokens} tok / ${m.decodeMs} ms)\n" +
                        "Backend: ${m.backend}"
                }
                else -> "Benchmark cancelled"
            }
            _state.update { it.copy(isBenchmarking = false, benchmarkResult = summary) }
            refreshEngineTelemetry()
        }
    }

    private fun formatMetrics(m: GenerationMetrics): String =
        "${m.generatedTokens} tok • ${"%.1f".format(m.decodeTokPerSec)} tok/s decode • " +
            "${"%.1f".format(m.prefillTokPerSec)} tok/s prefill (${m.totalMs} ms)"

    override fun onCleared() {
        micJob?.cancel()
        inferenceJob?.cancel()
        client.disconnect()
        super.onCleared()
    }
}
