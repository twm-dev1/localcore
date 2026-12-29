package com.localcore.app.engine

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineMoonshineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.localcore.app.models.AsrFormat
import com.localcore.app.models.InstalledModel
import com.localcore.sdk.TranscriptionSegment
import java.io.File

/**
 * Offline & live-segmented Speech-to-Text engine powered by sherpa-onnx 2.0.4 + Silero VAD.
 * Supports Moonshine (v1/v2 quantized), NVIDIA Parakeet TDT (nemo_transducer), SenseVoice, and Whisper.
 */
class SherpaSpeechEngine {
    private var recognizer: OfflineRecognizer? = null
    private var loadedAsrPath: String? = null
    private var loadedThreads: Int = 4

    private var vad: Vad? = null
    private var loadedVadPath: String? = null

    val isAsrLoaded: Boolean get() = recognizer != null
    val isVadLoaded: Boolean get() = vad != null

    @Synchronized
    fun ensureAsrLoaded(model: InstalledModel, threads: Int) {
        if (recognizer != null && loadedAsrPath == model.localPath && loadedThreads == threads) return
        unloadAsr()

        val root = File(model.localPath)
        require(root.exists()) { "ASR model path not found: ${model.localPath}" }

        val files = root.walkTopDown().filter { it.isFile }.toList()
        val tokens = files.firstOrNull { it.name == "tokens.txt" }
            ?: error("Missing tokens.txt in ASR model directory")

        val format = detectAsrFormat(model.asrFormat, files)
        val modelConfig = OfflineModelConfig().apply {
            this.tokens = tokens.absolutePath
            this.numThreads = threads.coerceIn(1, 6)
            this.provider = "cpu"
            this.debug = false

            when (format) {
                AsrFormat.MOONSHINE -> {
                    val pre = findModelFile(files, "preprocess")
                    val enc = findModelFile(files, "encode")
                    val merged = findModelFile(files, "decoder_model_merged", "merged")
                    val uncached = findModelFile(files, "uncached_decode")
                    val cached = findModelFile(files, "cached_decode")
                    moonshine = OfflineMoonshineModelConfig().apply {
                        preprocessor = pre?.absolutePath.orEmpty()
                        encoder = enc?.absolutePath ?: error("Missing Moonshine encoder (.onnx/.ort)")
                        if (merged != null) {
                            mergedDecoder = merged.absolutePath
                        } else {
                            uncachedDecoder = uncached?.absolutePath.orEmpty()
                            cachedDecoder = cached?.absolutePath.orEmpty()
                        }
                    }
                }

                AsrFormat.PARAKEET_TDT -> {
                    val enc = findModelFile(files, "encoder") ?: error("Missing transducer encoder (.onnx/.ort)")
                    val dec = findModelFile(files, "decoder") ?: error("Missing transducer decoder (.onnx/.ort)")
                    val joiner = findModelFile(files, "joiner") ?: error("Missing transducer joiner (.onnx/.ort)")
                    transducer = OfflineTransducerModelConfig().apply {
                        encoder = enc.absolutePath
                        decoder = dec.absolutePath
                        this.joiner = joiner.absolutePath
                    }
                    modelType = "nemo_transducer"
                }

                AsrFormat.SENSE_VOICE -> {
                    val m = findModelFile(files, "model.int8", "model") ?: error("Missing SenseVoice model (.onnx/.ort)")
                    senseVoice = OfflineSenseVoiceModelConfig().apply {
                        this.model = m.absolutePath
                        language = ""
                        useInverseTextNormalization = true
                    }
                }

                AsrFormat.WHISPER, AsrFormat.NONE -> {
                    val enc = findModelFile(files, "encoder") ?: error("Missing Whisper encoder (.onnx/.ort)")
                    val dec = findModelFile(files, "decoder") ?: error("Missing Whisper decoder (.onnx/.ort)")
                    whisper = OfflineWhisperModelConfig().apply {
                        encoder = enc.absolutePath
                        decoder = dec.absolutePath
                        language = ""
                        task = "transcribe"
                    }
                }
            }
        }

        val config = OfflineRecognizerConfig().apply {
            featConfig = FeatureConfig(sampleRate = 16_000, featureDim = 80)
            this.modelConfig = modelConfig
            decodingMethod = "greedy_search"
        }

        recognizer = OfflineRecognizer(assetManager = null, config = config)
        loadedAsrPath = model.localPath
        loadedThreads = threads
    }

    @Synchronized
    fun ensureVadLoaded(vadModel: InstalledModel?) {
        if (vadModel == null || !File(vadModel.localPath).isFile) {
            unloadVad()
            return
        }
        if (vad != null && loadedVadPath == vadModel.localPath) return
        unloadVad()

        val silero = SileroVadModelConfig().apply {
            model = vadModel.localPath
            threshold = 0.5f
            minSilenceDuration = 0.45f
            minSpeechDuration = 0.25f
            windowSize = 512
            maxSpeechDuration = 25f
        }
        val cfg = VadModelConfig().apply {
            sileroVadModelConfig = silero
            sampleRate = 16_000
            numThreads = 1
            provider = "cpu"
            debug = false
        }
        vad = Vad(assetManager = null, config = cfg)
        loadedVadPath = vadModel.localPath
    }

    @Synchronized
    fun transcribe16k(
        samples: FloatArray,
        useVad: Boolean,
        isCancelled: () -> Boolean,
        onSegment: (TranscriptionSegment) -> Unit,
    ): List<TranscriptionSegment> {
        val rec = recognizer ?: error("ASR recognizer is not loaded")
        if (samples.isEmpty()) return emptyList()

        val activeVad = if (useVad) vad else null
        val segments = mutableListOf<TranscriptionSegment>()

        if (activeVad != null) {
            activeVad.reset()
            val windowSize = 512
            var offset = 0
            while (offset < samples.size && !isCancelled()) {
                val end = minOf(offset + windowSize, samples.size)
                val chunk = if (end - offset == windowSize) {
                    samples.copyOfRange(offset, end)
                } else {
                    FloatArray(windowSize).also { samples.copyInto(it, 0, offset, end) }
                }
                activeVad.acceptWaveform(chunk)
                while (!activeVad.empty() && !isCancelled()) {
                    val seg = activeVad.front()
                    activeVad.pop()
                    val text = decodeChunk(rec, seg.samples).trim()
                    if (text.isNotEmpty()) {
                        val startMs = (seg.start * 1000L) / 16_000L
                        val endMs = startMs + (seg.samples.size * 1000L) / 16_000L
                        val item = TranscriptionSegment(startMs, endMs, text)
                        segments += item
                        onSegment(item)
                    }
                }
                offset += windowSize
            }
            activeVad.flush()
            while (!activeVad.empty() && !isCancelled()) {
                val seg = activeVad.front()
                activeVad.pop()
                val text = decodeChunk(rec, seg.samples).trim()
                if (text.isNotEmpty()) {
                    val startMs = (seg.start * 1000L) / 16_000L
                    val endMs = startMs + (seg.samples.size * 1000L) / 16_000L
                    val item = TranscriptionSegment(startMs, endMs, text)
                    segments += item
                    onSegment(item)
                }
            }
        }

        // Fallback if VAD wasn't loaded or found no segments on short audio
        if (segments.isEmpty() && !isCancelled()) {
            val chunkLen = 16_000 * 25
            var offset = 0
            while (offset < samples.size && !isCancelled()) {
                val end = minOf(offset + chunkLen, samples.size)
                val slice = samples.copyOfRange(offset, end)
                val text = decodeChunk(rec, slice).trim()
                if (text.isNotEmpty()) {
                    val startMs = (offset * 1000L) / 16_000L
                    val endMs = (end * 1000L) / 16_000L
                    val item = TranscriptionSegment(startMs, endMs, text)
                    segments += item
                    onSegment(item)
                }
                offset = end
            }
        }

        return segments
    }

    @Synchronized
    fun decodeChunk(samples: FloatArray): String {
        val rec = recognizer ?: error("ASR recognizer is not loaded")
        return decodeChunk(rec, samples)
    }

    private fun decodeChunk(rec: OfflineRecognizer, samples: FloatArray): String {
        val stream = rec.createStream()
        return try {
            stream.acceptWaveform(samples, 16_000)
            rec.decode(stream)
            rec.getResult(stream).text
        } finally {
            stream.release()
        }
    }

    @Synchronized
    fun unloadAsr() {
        runCatching { recognizer?.release() }
        recognizer = null
        loadedAsrPath = null
    }

    @Synchronized
    fun unloadVad() {
        runCatching { vad?.release() }
        vad = null
        loadedVadPath = null
    }

    @Synchronized
    fun unloadAll() {
        unloadAsr()
        unloadVad()
    }

    internal fun detectAsrFormat(hint: AsrFormat, files: List<File>): AsrFormat {
        if (hint != AsrFormat.NONE) return hint
        val names = files.map { it.name.lowercase() }
        return when {
            names.any { it.contains("joiner") && isModelWeight(it) } -> AsrFormat.PARAKEET_TDT
            names.any { (it.contains("merged") || it.contains("uncached_decode") || it.contains("preprocess")) && isModelWeight(it) } -> AsrFormat.MOONSHINE
            names.any { it.contains("sense") || (it == "model.int8.onnx" && names.none { n -> n.contains("encoder") }) } -> AsrFormat.SENSE_VOICE
            else -> AsrFormat.WHISPER
        }
    }

    internal fun findModelFile(files: List<File>, vararg patterns: String): File? {
        val modelFiles = files.filter { isModelWeight(it.name) }
        for (pat in patterns) {
            val int8Match = modelFiles.firstOrNull {
                it.name.contains(pat, ignoreCase = true) && it.name.contains("int8", ignoreCase = true)
            }
            if (int8Match != null) return int8Match
            val anyMatch = modelFiles.firstOrNull { it.name.contains(pat, ignoreCase = true) }
            if (anyMatch != null) return anyMatch
        }
        return null
    }

    private fun isModelWeight(name: String): Boolean =
        name.endsWith(".onnx", ignoreCase = true) || name.endsWith(".ort", ignoreCase = true)
}
