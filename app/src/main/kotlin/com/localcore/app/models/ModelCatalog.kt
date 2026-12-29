package com.localcore.app.models

import org.json.JSONObject

enum class ModelRole(
    val wireName: String,
    val displayName: String,
    val shortLabel: String,
    val functionSummary: String,
) {
    LLM("llm", "Text & Writing", "Text", "Chat, summarize, rewrite, and translate"),
    TRANSLATION("translation", "Translation", "Translate", "Dedicated offline translation across 55 languages"),
    ASR("asr", "Speech", "Speech", "Live transcription and voice recordings"),
    VAD("vad", "Speech Detection", "Voice Detection", "Timestamps and silence detection for audio"),
    VISION_MMPROJ("vision_mmproj", "Vision", "Vision", "Image description and photo text"),
    EMBEDDINGS("embeddings", "Semantic Search", "Search", "Private search for notes and documents");

    companion object {
        fun fromWire(value: String): ModelRole? = entries.firstOrNull { it.wireName == value }
    }
}

enum class AsrFormat {
    NONE,
    MOONSHINE,
    PARAKEET_TDT,
    SENSE_VOICE,
    WHISPER,
}

data class CatalogModel(
    val id: String,
    val name: String,
    val role: ModelRole,
    val sizeBytes: Long,
    val url: String,
    val sha256: String,
    val fileName: String,
    val description: String,
    val displayTitle: String = name,
    val tierLabel: String = "",
    val userDescription: String = description,
    val recommended: Boolean = false,
    val isTarBz2: Boolean = false,
    val asrFormat: AsrFormat = AsrFormat.NONE,
    val pairedLlmId: String? = null,
)

data class InstalledModel(
    val id: String,
    val name: String,
    val role: ModelRole,
    val localPath: String, // File path for GGUF/ONNX, or extracted directory path for tar.bz2 ASR bundles
    val sizeBytes: Long,
    val sha256Verified: Boolean,
    val asrFormat: AsrFormat = AsrFormat.NONE,
    val pairedLlmId: String? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("role", role.wireName)
        .put("localPath", localPath)
        .put("sizeBytes", sizeBytes)
        .put("sha256Verified", sha256Verified)
        .put("asrFormat", asrFormat.name)
        .apply { if (pairedLlmId != null) put("pairedLlmId", pairedLlmId) }

    companion object {
        fun fromJson(obj: JSONObject): InstalledModel? {
            val role = ModelRole.fromWire(obj.optString("role")) ?: return null
            return InstalledModel(
                id = obj.optString("id"),
                name = obj.optString("name"),
                role = role,
                localPath = obj.optString("localPath"),
                sizeBytes = obj.optLong("sizeBytes", 0L),
                sha256Verified = obj.optBoolean("sha256Verified", false),
                asrFormat = runCatching { AsrFormat.valueOf(obj.optString("asrFormat", "NONE")) }.getOrDefault(AsrFormat.NONE),
                pairedLlmId = obj.optString("pairedLlmId").takeIf { it.isNotBlank() },
            )
        }
    }
}

data class EngineSettings(
    val threads: Int = 5,
    val contextLength: Int = 4096,
    val quantizedKvCache: Boolean = true,
    val pinBigCores: Boolean = true,
    val idleUnloadSeconds: Int = 120,
    val maxRamBudgetMb: Int = 4096,
    val backendPreference: String = "CPU_KLEIDIAI_ARMV9",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("threads", threads)
        .put("contextLength", contextLength)
        .put("quantizedKvCache", quantizedKvCache)
        .put("pinBigCores", pinBigCores)
        .put("idleUnloadSeconds", idleUnloadSeconds)
        .put("maxRamBudgetMb", maxRamBudgetMb)
        .put("backendPreference", backendPreference)

    companion object {
        fun fromJson(obj: JSONObject): EngineSettings = EngineSettings(
            threads = obj.optInt("threads", 5).coerceIn(1, 8),
            contextLength = obj.optInt("contextLength", 4096).coerceIn(1024, 16384),
            quantizedKvCache = obj.optBoolean("quantizedKvCache", true),
            pinBigCores = obj.optBoolean("pinBigCores", true),
            idleUnloadSeconds = obj.optInt("idleUnloadSeconds", 120).coerceIn(0, 3600),
            maxRamBudgetMb = obj.optInt("maxRamBudgetMb", 4096).coerceIn(0, 16384),
            backendPreference = obj.optString("backendPreference", "CPU_KLEIDIAI_ARMV9"),
        )
    }
}

object ModelCatalog {
    val entries: List<CatalogModel> = listOf(
        CatalogModel(
            id = "gemma-3n-e2b-q4_0",
            name = "Gemma 3n E2B Instruct (Q4_0 • KleidiAI)",
            role = ModelRole.LLM,
            sizeBytes = 2_965_687_648L,
            url = "https://huggingface.co/unsloth/gemma-3n-E2B-it-GGUF/resolve/main/gemma-3n-E2B-it-Q4_0.gguf",
            sha256 = "257b9e470a88e287aa72968726701142264f0092fd5af74f256e9c1ce522a06a",
            fileName = "gemma-3n-E2B-it-Q4_0.gguf",
            description = "Gemini Nano's open sibling (~2B active MatFormer params). Q4_0 unlocks ARM KleidiAI SME/I8MM weight repacking for top decode speed.",
            displayTitle = "Gemma 3n",
            tierLabel = "Fast",
            userDescription = "Fast everyday model for summaries, rewrites, and quick answers.",
            recommended = true,
        ),
        CatalogModel(
            id = "gemma-3-4b-q4_0",
            name = "Gemma 3 4B Instruct (Q4_0 • KleidiAI)",
            role = ModelRole.LLM,
            sizeBytes = 2_369_929_632L,
            url = "https://huggingface.co/bartowski/google_gemma-3-4b-it-GGUF/resolve/main/google_gemma-3-4b-it-Q4_0.gguf",
            sha256 = "824eac1a66f41074afa1e4dc8834216505c32175878b44a929c50c1baf05720e",
            fileName = "google_gemma-3-4b-it-Q4_0.gguf",
            description = "Faster KleidiAI-repacked Q4_0 build of Gemma 3 4B (~2.37 GB). Compatible with the Gemma 3 4B Vision projector.",
            displayTitle = "Gemma 3 (4B)",
            tierLabel = "Balanced",
            userDescription = "Strong writing and reasoning. Works with the Gemma 3 Vision add-on.",
            recommended = true,
        ),
        CatalogModel(
            id = "gemma-3-4b-q4",
            name = "Gemma 3 4B Instruct (Q4_K_M)",
            role = ModelRole.LLM,
            sizeBytes = 2_489_757_856L,
            url = "https://huggingface.co/ggml-org/gemma-3-4b-it-GGUF/resolve/main/gemma-3-4b-it-Q4_K_M.gguf",
            sha256 = "882e8d2db44dc554fb0ea5077cb7e4bc49e7342a1f0da57901c0802ea21a0863",
            fileName = "gemma-3-4b-it-Q4_K_M.gguf",
            description = "Slightly higher precision Q4_K_M (~2.49 GB), also KleidiAI-accelerated. Pairs with Gemma 3 Vision projector.",
            displayTitle = "Gemma 3 (4B High Precision)",
            tierLabel = "Best quality",
            userDescription = "Higher-precision Gemma 3 for richer responses and vision tasks.",
        ),
        CatalogModel(
            id = "gemma-3-4b-mmproj",
            name = "Gemma 3 4B Vision Projector (mmproj)",
            role = ModelRole.VISION_MMPROJ,
            sizeBytes = 851_251_104L,
            url = "https://huggingface.co/ggml-org/gemma-3-4b-it-GGUF/resolve/main/mmproj-model-f16.gguf",
            sha256 = "8c0fb064b019a6972856aaae2c7e4792858af3ca4561be2dbf649123ba6c40cb",
            fileName = "gemma-3-4b-mmproj-f16.gguf",
            description = "Adds offline image description & OCR to Gemma 3 4B (~851 MB).",
            displayTitle = "Gemma 3 Vision",
            tierLabel = "Recommended",
            userDescription = "Adds image understanding and text reading to Gemma 3 (4B).",
            recommended = true,
            pairedLlmId = "gemma-3-4b",
        ),
        CatalogModel(
            id = "qwen3-1.7b-q4_0",
            name = "Qwen3 1.7B Instruct (Q4_0 • KleidiAI)",
            role = ModelRole.LLM,
            sizeBytes = 1_056_782_912L,
            url = "https://huggingface.co/unsloth/Qwen3-1.7B-GGUF/resolve/main/Qwen3-1.7B-Q4_0.gguf",
            sha256 = "c876f159707a4e4f70e045106c69db15bfc935a4981706fd4f65c6e7ea1e81c5",
            fileName = "Qwen3-1.7B-Q4_0.gguf",
            description = "Ultra-snappy KleidiAI Q4_0 (~1.06 GB) for high decode tok/s on daily tasks.",
            displayTitle = "Qwen 3 Compact",
            tierLabel = "Fast",
            userDescription = "Lightweight and very responsive for quick summaries and edits.",
            recommended = true,
        ),
        CatalogModel(
            id = "qwen3-4b-q4",
            name = "Qwen3 4B Instruct (Q4_K_M)",
            role = ModelRole.LLM,
            sizeBytes = 2_497_280_256L,
            url = "https://huggingface.co/Qwen/Qwen3-4B-GGUF/resolve/main/Qwen3-4B-Q4_K_M.gguf",
            sha256 = "7485fe6f11af29433bc51cab58009521f205840f5b4ae3a32fa7f92e8534fdf5",
            fileName = "Qwen3-4B-Q4_K_M.gguf",
            description = "Strong multilingual reasoning, translation, and structured JSON output (~2.5 GB).",
            displayTitle = "Qwen 3 (4B)",
            tierLabel = "Best quality",
            userDescription = "Strong multilingual translation, reasoning, and structured output.",
        ),
        CatalogModel(
            id = "qwen3-1.7b-q4",
            name = "Qwen3 1.7B Instruct (Q4_K_M)",
            role = ModelRole.LLM,
            sizeBytes = 1_107_409_472L,
            url = "https://huggingface.co/unsloth/Qwen3-1.7B-GGUF/resolve/main/Qwen3-1.7B-Q4_K_M.gguf",
            sha256 = "b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897",
            fileName = "Qwen3-1.7B-Q4_K_M.gguf",
            description = "Fast, low-RAM daily driver (~1.1 GB) for snappy summarization and translation.",
            displayTitle = "Qwen 3 Compact (High Precision)",
            tierLabel = "Balanced",
            userDescription = "Compact everyday model with slightly higher precision.",
        ),
        CatalogModel(
            id = "gemma-3-1b-q4",
            name = "Gemma 3 1B Instruct (Q4_K_M)",
            role = ModelRole.LLM,
            sizeBytes = 806_058_240L,
            url = "https://huggingface.co/ggml-org/gemma-3-1b-it-GGUF/resolve/main/gemma-3-1b-it-Q4_K_M.gguf",
            sha256 = "8ccc5cd1f1b3602548715ae25a66ed73fd5dc68a210412eea643eb20eb75a135",
            fileName = "gemma-3-1b-it-Q4_K_M.gguf",
            description = "Ultra-lightweight (~806 MB) for quick setup and low-latency text tasks.",
            displayTitle = "Gemma 3 Mini",
            tierLabel = "Lightweight",
            userDescription = "Smallest text model for fast setup and minimal memory use.",
        ),
        CatalogModel(
            id = "translategemma-4b-q4",
            name = "TranslateGemma 4B Instruct (Q4_K_M)",
            role = ModelRole.TRANSLATION,
            sizeBytes = 2_489_909_760L,
            url = "https://huggingface.co/mradermacher/translategemma-4b-it-GGUF/resolve/main/translategemma-4b-it.Q4_K_M.gguf",
            sha256 = "81200d03e843d2ec1ece6eeafe7d13cb6e5211e1fcd336ade55790b683a08330",
            fileName = "translategemma-4b-it.Q4_K_M.gguf",
            description = "Google's open Gemma 3 translation specialist across 55 languages (~2.49 GB, Q4_K_M KleidiAI-accelerated).",
            displayTitle = "TranslateGemma (4B)",
            tierLabel = "55 languages",
            userDescription = "Dedicated high-accuracy translator for English, Spanish, Russian, German, French, and 50 more languages.",
            recommended = true,
        ),
        CatalogModel(
            id = "bge-small-en-q8",
            name = "BGE Small EN v1.5 (Q8_0 Embeddings)",
            role = ModelRole.EMBEDDINGS,
            sizeBytes = 36_685_152L,
            url = "https://huggingface.co/ggml-org/bge-small-en-v1.5-Q8_0-GGUF/resolve/main/bge-small-en-v1.5-q8_0.gguf",
            sha256 = "f046db1dc724cf4f6f0a0c5917e922823b73eb1d27b8f9a9c2797f7866974804",
            fileName = "bge-small-en-v1.5-q8_0.gguf",
            description = "Fast 384-dim semantic embeddings (~37 MB) for Notebook RAG & Journal search.",
            displayTitle = "BGE English Search",
            tierLabel = "Fast",
            userDescription = "Powers fast semantic search across notes, journals, and documents.",
            recommended = true,
        ),
        CatalogModel(
            id = "moonshine-tiny-en",
            name = "Moonshine Tiny EN (Quantized ASR)",
            role = ModelRole.ASR,
            sizeBytes = 29_858_559L,
            url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-moonshine-tiny-en-quantized-2026-02-27.tar.bz2",
            sha256 = "9ec31b342d8fa3240c3b81b8f82e1cf7e3ac467c93ca5a999b741d5887164f8d",
            fileName = "sherpa-onnx-moonshine-tiny-en-quantized-2026-02-27.tar.bz2",
            description = "Ultra-fast ~30 MB English speech-to-text for live Recorder & Voice Journal.",
            displayTitle = "Moonshine English",
            tierLabel = "Fast",
            userDescription = "Very fast, lightweight English transcription for live recording.",
            recommended = true,
            isTarBz2 = true,
            asrFormat = AsrFormat.MOONSHINE,
        ),
        CatalogModel(
            id = "parakeet-tdt-0.6b-v3",
            name = "NVIDIA Parakeet TDT 0.6B v3 Multilingual (INT8 ASR)",
            role = ModelRole.ASR,
            sizeBytes = 488_140_948L,
            url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2",
            sha256 = "45894326b0394a80b928be7f80dad937e94275acd0ebbd8de356c95f4d539f9d",
            fileName = "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2",
            description = "Fast INT8 multilingual ASR (~488 MB) across 25 European languages (EN, ES, RU, DE, FR, IT, PL, UK, etc.) with auto punctuation.",
            displayTitle = "Parakeet Multilingual",
            tierLabel = "25 European languages",
            userDescription = "Fast, accurate voice recognition for English, Spanish, Russian, German, French, and 20 more European languages.",
            recommended = true,
            isTarBz2 = true,
            asrFormat = AsrFormat.PARAKEET_TDT,
        ),
        CatalogModel(
            id = "parakeet-tdt-0.6b-v2",
            name = "NVIDIA Parakeet TDT 0.6B v2 (INT8 ASR)",
            role = ModelRole.ASR,
            sizeBytes = 482_423_982L,
            url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8.tar.bz2",
            sha256 = "32138e576b4f074155bb3c51f3a7c242c741948b5fce2c6e670cfbf43ccd4775",
            fileName = "sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8.tar.bz2",
            description = "High-accuracy English ASR (~482 MB) with automatic punctuation & capitalization.",
            displayTitle = "Parakeet English",
            tierLabel = "Best quality",
            userDescription = "High-accuracy English transcription with punctuation and capitalization.",
            isTarBz2 = true,
            asrFormat = AsrFormat.PARAKEET_TDT,
        ),
        CatalogModel(
            id = "sense-voice-multi",
            name = "SenseVoice Multilingual (INT8 ASR)",
            role = ModelRole.ASR,
            sizeBytes = 165_783_878L,
            url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09.tar.bz2",
            sha256 = "7305f7905bfcf77fa0b39388a313f3da35c68d971661a65475b56fb2162c8e63",
            fileName = "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09.tar.bz2",
            description = "Fast multilingual ASR (~166 MB: EN, ZH, JA, KO, YUE) with punctuation.",
            displayTitle = "SenseVoice Multilingual",
            tierLabel = "Multilingual",
            userDescription = "Fast transcription supporting English, Chinese, Japanese, Korean, and Cantonese.",
            isTarBz2 = true,
            asrFormat = AsrFormat.SENSE_VOICE,
        ),
        CatalogModel(
            id = "silero-vad",
            name = "Silero VAD (ONNX)",
            role = ModelRole.VAD,
            sizeBytes = 643_854L,
            url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx",
            sha256 = "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6",
            fileName = "silero_vad.onnx",
            description = "Lightweight Voice Activity Detector (644 KB) for timestamped speech segmentation.",
            displayTitle = "Silero Voice Detection",
            tierLabel = "Lightweight",
            userDescription = "Adds accurate timestamps and silence splitting to voice transcripts.",
            recommended = true,
        ),
    )

    fun findById(id: String): CatalogModel? = entries.firstOrNull { it.id == id }

    fun displayTitleFor(id: String, fallbackName: String): String =
        findById(id)?.displayTitle ?: fallbackName
}
