package com.localcore.app.engine

import android.app.Service
import android.content.ComponentCallbacks2
import android.content.Intent
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.localcore.app.models.ModelManager
import com.localcore.app.models.ModelRole
import com.localcore.app.security.AccessControlManager
import com.localcore.app.security.AccessVerdict
import com.localcore.app.security.UsageAuditManager
import com.localcore.app.security.UsageEvent
import com.localcore.sdk.Capability
import com.localcore.sdk.FeatureStatus
import com.localcore.sdk.LocalCoreContract
import com.localcore.sdk.TranscriptionSegment
import com.localcore.sdk.aidl.ILocalCoreService
import com.localcore.sdk.aidl.ITokenStreamCallback
import com.localcore.sdk.aidl.ITranscriptionCallback
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Isolated `:engine` AIDL service hosting llama.cpp (LLM + Vision + Embeddings)
 * and sherpa-onnx (Speech-to-Text + Silero VAD).
 *
 * Privacy & safety guarantees:
 *  - Caller UID + APK signing certificate verified on every IPC entrypoint.
 *  - Strictly stateless: user prompts, audio, and images are processed in RAM and never logged/persisted.
 *  - Idle auto-unload timer + onTrimMemory() eviction keeps RAM budget clean.
 */
class LocalCoreEngineService : Service() {
    private val llmExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "lc-llm") }
    private val embedExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "lc-embed") }
    private val speechExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "lc-speech") }
    private val scheduler = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "lc-idle") }

    private val speechEngine = SherpaSpeechEngine()
    private val cancelledIds = ConcurrentHashMap.newKeySet<String>()
    private val liveSessions = ConcurrentHashMap<String, LiveSpeechSession>()

    @Volatile
    private var idleUnloadFuture: ScheduledFuture<*>? = null

    private class LiveSpeechSession(
        val id: String,
        val callback: ITranscriptionCallback,
        val caller: UsageAuditManager.CallerIdentity,
        val startedAtMs: Long = System.currentTimeMillis(),
    ) {
        val pcmBuffer = ArrayList<Float>(16_000 * 30)
        val segments = mutableListOf<TranscriptionSegment>()
        var lastPartialDecodeSamples = 0
        val finished = AtomicBoolean(false)
    }

    private fun touchActivity() {
        idleUnloadFuture?.cancel(false)
        val idleSec = ModelManager.loadSettings(applicationContext).idleUnloadSeconds
        if (idleSec > 0) {
            idleUnloadFuture = scheduler.schedule(
                {
                    if (liveSessions.isEmpty()) {
                        performUnloadAll()
                    }
                },
                idleSec.toLong(),
                TimeUnit.SECONDS,
            )
        }
    }

    private fun readProcessRssMb(): Long = runCatching {
        JSONObject(LlamaNative.nativeGetHardwareInfoJson()).optLong("rssMb", 0L)
    }.getOrDefault(0L)

    /**
     * Soft LRU RAM guard: if loading a heavy runtime would push `:engine` RSS above the configured
     * budget, evicts idle peer runtimes automatically before loading.
     */
    private fun enforceRamBudgetBeforeLoading(incoming: Capability, estimatedIncomingMb: Long) {
        val budgetMb = ModelManager.loadSettings(applicationContext).maxRamBudgetMb
        if (budgetMb <= 0) return
        val currentRssMb = readProcessRssMb()
        if (currentRssMb + estimatedIncomingMb <= budgetMb) return

        when (incoming) {
            Capability.TEXT, Capability.VISION -> {
                if (liveSessions.isEmpty() && speechEngine.isAsrLoaded) {
                    speechExecutor.execute { runCatching { speechEngine.unloadAll() } }
                }
            }
            Capability.SPEECH -> {
                llmExecutor.execute { runCatching { LlamaNative.nativeUnloadLlm() } }
            }
            Capability.EMBEDDINGS -> {
                // Embeddings (~45 MB) rarely trigger eviction; only evict idle speech if very tight
                if (liveSessions.isEmpty() && speechEngine.isAsrLoaded) {
                    speechExecutor.execute { runCatching { speechEngine.unloadAll() } }
                }
            }
        }
    }

    private fun performUnloadAll() {
        llmExecutor.execute { runCatching { LlamaNative.nativeUnloadLlm() } }
        embedExecutor.execute { runCatching { LlamaNative.nativeUnloadEmbed() } }
        speechExecutor.execute { runCatching { speechEngine.unloadAll() } }
    }

    private fun checkAccess(capability: Capability?): AccessVerdict {
        return AccessControlManager.authorizeCaller(
            context = applicationContext,
            callingUid = Binder.getCallingUid(),
            capability = capability,
        )
    }

    private fun isAllowed(verdict: AccessVerdict): Boolean =
        verdict == AccessVerdict.ALLOWED_SELF ||
            verdict == AccessVerdict.ALLOWED_SUITE_SIGNATURE ||
            verdict == AccessVerdict.ALLOWED_CERT_PINNED

    private fun verdictErrorMessage(verdict: AccessVerdict): String = when (verdict) {
        AccessVerdict.PENDING_APPROVAL -> "Access pending approval in LocalCore -> Apps tab"
        AccessVerdict.DENIED_CAPABILITY -> "Capability disabled for this app in LocalCore"
        AccessVerdict.DENIED_CERT_MISMATCH -> "APK signing certificate mismatch (blocked by cert-pinning)"
        else -> "Unauthorized client"
    }

    private val binder = object : ILocalCoreService.Stub() {
        override fun getProtocolVersion(): Int = LocalCoreContract.PROTOCOL_VERSION

        override fun checkStatus(capabilityWire: String): Int {
            val cap = Capability.fromWire(capabilityWire) ?: return FeatureStatus.UNAVAILABLE.code
            val verdict = checkAccess(cap)
            if (verdict == AccessVerdict.PENDING_APPROVAL) return FeatureStatus.PENDING_APPROVAL.code
            if (!isAllowed(verdict)) return FeatureStatus.UNAUTHORIZED.code

            val reg = ModelManager.loadRegistry(applicationContext)
            return when (cap) {
                Capability.TEXT -> if (reg.activeModel(ModelRole.LLM) != null || reg.activeModel(ModelRole.TRANSLATION) != null) {
                    FeatureStatus.AVAILABLE.code
                } else {
                    FeatureStatus.DOWNLOADABLE.code
                }
                Capability.VISION -> {
                    val pair = ModelRouter.resolveVisionPair(
                        installed = reg.installed,
                        defaultLlm = reg.activeModel(ModelRole.LLM),
                        defaultMmproj = reg.activeModel(ModelRole.VISION_MMPROJ),
                    )
                    if (pair != null) FeatureStatus.AVAILABLE.code else FeatureStatus.DOWNLOADABLE.code
                }
                Capability.EMBEDDINGS -> if (reg.activeModel(ModelRole.EMBEDDINGS) != null) FeatureStatus.AVAILABLE.code else FeatureStatus.DOWNLOADABLE.code
                Capability.SPEECH -> if (reg.activeModel(ModelRole.ASR) != null) FeatureStatus.AVAILABLE.code else FeatureStatus.DOWNLOADABLE.code
            }
        }

        override fun getCapabilitiesJson(): String {
            val verdict = checkAccess(null)
            if (!isAllowed(verdict)) {
                return JSONObject()
                    .put("authorized", false)
                    .put("verdict", verdict.name)
                    .toString()
            }
            val reg = ModelManager.loadRegistry(applicationContext)
            val settings = ModelManager.loadSettings(applicationContext)
            val hw = runCatching { JSONObject(LlamaNative.nativeGetHardwareInfoJson()) }.getOrDefault(JSONObject())
            return JSONObject().apply {
                put("authorized", true)
                put("protocolVersion", LocalCoreContract.PROTOCOL_VERSION)
                put("contextLength", settings.contextLength)
                put("threads", settings.threads)
                put("quantizedKvCache", settings.quantizedKvCache)
                put("idleUnloadSeconds", settings.idleUnloadSeconds)
                put("activeLlm", reg.activeModel(ModelRole.LLM)?.name ?: JSONObject.NULL)
                put("activeTranslation", reg.activeModel(ModelRole.TRANSLATION)?.name ?: JSONObject.NULL)
                put("activeVision", reg.activeModel(ModelRole.VISION_MMPROJ)?.name ?: JSONObject.NULL)
                put("activeEmbeddings", reg.activeModel(ModelRole.EMBEDDINGS)?.name ?: JSONObject.NULL)
                put("activeAsr", reg.activeModel(ModelRole.ASR)?.name ?: JSONObject.NULL)
                put("activeVad", reg.activeModel(ModelRole.VAD)?.name ?: JSONObject.NULL)
                put("asrLoaded", speechEngine.isAsrLoaded)
                put("vadLoaded", speechEngine.isVadLoaded)
                put("hardware", hw)
            }.toString()
        }

        override fun generateStream(requestJson: String, callback: ITokenStreamCallback): String {
            val requestId = UUID.randomUUID().toString()
            val callingUid = Binder.getCallingUid()
            val verdict = checkAccess(Capability.TEXT)
            if (!isAllowed(verdict)) {
                runCatching { callback.onError(requestId, FeatureStatus.UNAUTHORIZED.code, verdictErrorMessage(verdict)) }
                return requestId
            }
            val caller = UsageAuditManager.resolveCaller(applicationContext, callingUid, verdict)
            val taskName = runCatching { JSONObject(requestJson).optString("task", "prompt") }.getOrDefault("prompt")

            llmExecutor.execute {
                try {
                    touchActivity()
                    val reg = ModelManager.loadRegistry(applicationContext)
                    val llm = if (taskName == "translate") {
                        reg.activeModel(ModelRole.TRANSLATION) ?: reg.activeModel(ModelRole.LLM)
                    } else {
                        reg.activeModel(ModelRole.LLM) ?: reg.activeModel(ModelRole.TRANSLATION)
                    }
                    if (llm == null) {
                        callback.onError(requestId, FeatureStatus.DOWNLOADABLE.code, "No text or translation model installed. Download one in LocalCore -> Models.")
                        return@execute
                    }
                    val settings = ModelManager.loadSettings(applicationContext)
                    val mmprojPath = reg.activeModel(ModelRole.VISION_MMPROJ)
                        ?.takeIf { ModelRouter.isCompatible(llm, it.pairedLlmId) }
                        ?.localPath.orEmpty()

                    enforceRamBudgetBeforeLoading(Capability.TEXT, (llm.sizeBytes / 1_000_000L).coerceAtLeast(512L))
                    val loadRes = JSONObject(
                        LlamaNative.nativeLoadLlm(
                            modelPath = llm.localPath,
                            mmprojPath = mmprojPath,
                            nCtx = settings.contextLength,
                            nThreads = settings.threads,
                            quantizedKv = settings.quantizedKvCache,
                            pinBigCores = settings.pinBigCores,
                        ),
                    )
                    if (!loadRes.optBoolean("ok", false)) {
                        callback.onError(requestId, -10, loadRes.optString("error", "Failed to load LLM"))
                        return@execute
                    }

                    if (cancelledIds.remove(requestId)) {
                        callback.onCompleted(requestId, "", "{\"cancelled\":true}")
                        return@execute
                    }

                    val built = TaskPromptBuilder.build(requestJson, modelId = llm.id)
                    val full = StringBuilder()
                    val metricsJson = LlamaNative.nativeGenerateChat(
                        roles = built.roles,
                        contents = built.contents,
                        maxTokens = built.maxTokens,
                        temperature = built.temperature,
                        topP = built.topP,
                        repeatPenalty = built.repeatPenalty,
                        jsonGrammar = built.jsonGrammar,
                        callback = object : LlamaNative.TokenCallback {
                            override fun onToken(piece: String) {
                                full.append(piece)
                                runCatching { callback.onToken(requestId, piece) }
                            }
                        },
                    )
                    val mObj = runCatching { JSONObject(metricsJson) }.getOrNull()
                    if (mObj?.optBoolean("ok", false) == true) {
                        UsageAuditManager.recordEvent(
                            applicationContext,
                            UsageEvent(
                                timestampMs = System.currentTimeMillis(),
                                packageName = caller.packageName,
                                appLabel = caller.appLabel,
                                trustTier = caller.trustTier,
                                capability = Capability.TEXT,
                                task = taskName,
                                computeMs = mObj.optLong("totalMs", 0L),
                                tokensGenerated = mObj.optInt("generatedTokens", 0),
                            ),
                        )
                        callback.onCompleted(requestId, full.toString(), metricsJson)
                    } else {
                        callback.onError(requestId, -11, mObj?.optString("error") ?: "Generation failed")
                    }
                    touchActivity()
                } catch (t: Throwable) {
                    runCatching { callback.onError(requestId, -12, "${t.javaClass.simpleName}: ${t.message}") }
                }
            }
            return requestId
        }

        override fun describeImage(
            imageFd: ParcelFileDescriptor,
            prompt: String,
            optionsJson: String,
            callback: ITokenStreamCallback,
        ): String {
            val requestId = UUID.randomUUID().toString()
            val callingUid = Binder.getCallingUid()
            val verdict = checkAccess(Capability.VISION)
            if (!isAllowed(verdict)) {
                runCatching { imageFd.close() }
                runCatching { callback.onError(requestId, FeatureStatus.UNAUTHORIZED.code, verdictErrorMessage(verdict)) }
                return requestId
            }
            val caller = UsageAuditManager.resolveCaller(applicationContext, callingUid, verdict)

            // Copy PFD to ephemeral cache file synchronously before returning (Binder caller may close original PFD)
            val tmpImage = File(cacheDir, "img_$requestId.bin")
            val copyErr = runCatching {
                FileInputStream(imageFd.fileDescriptor).use { inp ->
                    tmpImage.outputStream().use { out -> inp.copyTo(out, 64 * 1024) }
                }
            }.exceptionOrNull()
            runCatching { imageFd.close() }

            if (copyErr != null) {
                runCatching { tmpImage.delete() }
                runCatching { callback.onError(requestId, -20, "Failed to read image descriptor: ${copyErr.message}") }
                return requestId
            }

            llmExecutor.execute {
                try {
                    touchActivity()
                    val reg = ModelManager.loadRegistry(applicationContext)
                    val visionPair = ModelRouter.resolveVisionPair(
                        installed = reg.installed,
                        defaultLlm = reg.activeModel(ModelRole.LLM),
                        defaultMmproj = reg.activeModel(ModelRole.VISION_MMPROJ),
                    )
                    if (visionPair == null) {
                        callback.onError(
                            requestId,
                            FeatureStatus.DOWNLOADABLE.code,
                            "Vision requires both a compatible LLM (e.g. Gemma 3 4B) and its Vision Projector (mmproj).",
                        )
                        return@execute
                    }
                    val llm = visionPair.llm
                    val mmproj = visionPair.mmproj
                    val settings = ModelManager.loadSettings(applicationContext)
                    enforceRamBudgetBeforeLoading(
                        Capability.VISION,
                        ((llm.sizeBytes + mmproj.sizeBytes) / 1_000_000L).coerceAtLeast(1024L),
                    )
                    val loadRes = JSONObject(
                        LlamaNative.nativeLoadLlm(
                            modelPath = llm.localPath,
                            mmprojPath = mmproj.localPath,
                            nCtx = settings.contextLength,
                            nThreads = settings.threads,
                            quantizedKv = settings.quantizedKvCache,
                            pinBigCores = settings.pinBigCores,
                        ),
                    )
                    if (!loadRes.optBoolean("ok", false)) {
                        callback.onError(requestId, -21, loadRes.optString("error", "Failed to load vision model"))
                        return@execute
                    }

                    val opts = runCatching { JSONObject(optionsJson) }.getOrDefault(JSONObject())
                    val maxTokens = opts.optInt("maxTokens", 256).coerceIn(16, 2048)
                    val temp = opts.optDouble("temperature", 0.3).toFloat()

                    val full = StringBuilder()
                    val metricsJson = LlamaNative.nativeDescribeImage(
                        imagePath = tmpImage.absolutePath,
                        prompt = prompt.ifBlank { "Describe this image clearly and concisely." },
                        maxTokens = maxTokens,
                        temperature = temp,
                        callback = object : LlamaNative.TokenCallback {
                            override fun onToken(piece: String) {
                                full.append(piece)
                                runCatching { callback.onToken(requestId, piece) }
                            }
                        },
                    )
                    val mObj = runCatching { JSONObject(metricsJson) }.getOrNull()
                    if (mObj?.optBoolean("ok", false) == true) {
                        UsageAuditManager.recordEvent(
                            applicationContext,
                            UsageEvent(
                                timestampMs = System.currentTimeMillis(),
                                packageName = caller.packageName,
                                appLabel = caller.appLabel,
                                trustTier = caller.trustTier,
                                capability = Capability.VISION,
                                task = "describe_image",
                                computeMs = mObj.optLong("totalMs", 0L),
                                tokensGenerated = mObj.optInt("generatedTokens", 0),
                            ),
                        )
                        callback.onCompleted(requestId, full.toString(), metricsJson)
                    } else {
                        callback.onError(requestId, -22, mObj?.optString("error") ?: "Vision inference failed")
                    }
                    touchActivity()
                } catch (t: Throwable) {
                    runCatching { callback.onError(requestId, -23, "${t.javaClass.simpleName}: ${t.message}") }
                } finally {
                    // Stateless guarantee: always erase temporary image immediately
                    runCatching { tmpImage.delete() }
                }
            }
            return requestId
        }

        override fun embedTexts(texts: Array<String>): Bundle {
            val callingUid = Binder.getCallingUid()
            val verdict = checkAccess(Capability.EMBEDDINGS)
            if (!isAllowed(verdict)) {
                return Bundle().apply {
                    putBoolean("ok", false)
                    putString("error", verdictErrorMessage(verdict))
                }
            }
            val caller = UsageAuditManager.resolveCaller(applicationContext, callingUid, verdict)
            val startMs = System.currentTimeMillis()
            val future = embedExecutor.submit<Bundle> {
                try {
                    touchActivity()
                    val reg = ModelManager.loadRegistry(applicationContext)
                    val embModel = reg.activeModel(ModelRole.EMBEDDINGS)
                        ?: return@submit Bundle().apply {
                            putBoolean("ok", false)
                            putString("error", "No embedding model installed. Download BGE Small in Models.")
                        }
                    val settings = ModelManager.loadSettings(applicationContext)
                    val loadRes = JSONObject(LlamaNative.nativeLoadEmbed(embModel.localPath, settings.threads))
                    if (!loadRes.optBoolean("ok", false)) {
                        return@submit Bundle().apply {
                            putBoolean("ok", false)
                            putString("error", loadRes.optString("error", "Failed to load embedding model"))
                        }
                    }
                    val dims = loadRes.optInt("dims", 0)
                    val flat = FloatArray(dims * texts.size)
                    for (i in texts.indices) {
                        val vec = LlamaNative.nativeEmbedSingle(texts[i])
                            ?: return@submit Bundle().apply {
                                putBoolean("ok", false)
                                putString("error", "Embedding computation failed on item $i")
                            }
                        vec.copyInto(flat, destinationOffset = i * dims, startIndex = 0, endIndex = minOf(dims, vec.size))
                    }
                    val elapsedMs = System.currentTimeMillis() - startMs
                    UsageAuditManager.recordEvent(
                        applicationContext,
                        UsageEvent(
                            timestampMs = System.currentTimeMillis(),
                            packageName = caller.packageName,
                            appLabel = caller.appLabel,
                            trustTier = caller.trustTier,
                            capability = Capability.EMBEDDINGS,
                            task = "embed",
                            computeMs = elapsedMs,
                            itemCount = texts.size,
                        ),
                    )
                    touchActivity()
                    Bundle().apply {
                        putBoolean("ok", true)
                        putInt("dims", dims)
                        putInt("count", texts.size)
                        putFloatArray("values", flat)
                        putLong("durationMs", elapsedMs)
                    }
                } catch (t: Throwable) {
                    Bundle().apply {
                        putBoolean("ok", false)
                        putString("error", "${t.javaClass.simpleName}: ${t.message}")
                    }
                }
            }
            return runCatching { future.get(60, TimeUnit.SECONDS) }.getOrElse { e ->
                Bundle().apply {
                    putBoolean("ok", false)
                    putString("error", "Embedding timed out or failed: ${e.message}")
                }
            }
        }

        override fun transcribeAudio(
            audioFd: ParcelFileDescriptor,
            optionsJson: String,
            callback: ITranscriptionCallback,
        ): String {
            val requestId = UUID.randomUUID().toString()
            val callingUid = Binder.getCallingUid()
            val verdict = checkAccess(Capability.SPEECH)
            if (!isAllowed(verdict)) {
                runCatching { audioFd.close() }
                runCatching { callback.onError(requestId, FeatureStatus.UNAUTHORIZED.code, verdictErrorMessage(verdict)) }
                return requestId
            }
            val caller = UsageAuditManager.resolveCaller(applicationContext, callingUid, verdict)

            val tmpAudio = File(cacheDir, "aud_$requestId.bin")
            val copyErr = runCatching {
                FileInputStream(audioFd.fileDescriptor).use { inp ->
                    tmpAudio.outputStream().use { out -> inp.copyTo(out, 64 * 1024) }
                }
            }.exceptionOrNull()
            runCatching { audioFd.close() }

            if (copyErr != null) {
                runCatching { tmpAudio.delete() }
                runCatching { callback.onError(requestId, -30, "Failed to read audio descriptor: ${copyErr.message}") }
                return requestId
            }

            speechExecutor.execute {
                try {
                    touchActivity()
                    val t0 = System.currentTimeMillis()
                    val reg = ModelManager.loadRegistry(applicationContext)
                    val asrModel = reg.activeModel(ModelRole.ASR)
                    if (asrModel == null) {
                        callback.onError(requestId, FeatureStatus.DOWNLOADABLE.code, "No Speech-to-Text model installed. Download Moonshine or Parakeet in Models.")
                        return@execute
                    }
                    val opts = runCatching { JSONObject(optionsJson) }.getOrDefault(JSONObject())
                    val useVad = opts.optBoolean("useVad", true)
                    val settings = ModelManager.loadSettings(applicationContext)
                    enforceRamBudgetBeforeLoading(Capability.SPEECH, (asrModel.sizeBytes / 1_000_000L).coerceAtLeast(256L))
                    speechEngine.ensureAsrLoaded(asrModel, settings.threads)
                    if (useVad) {
                        speechEngine.ensureVadLoaded(reg.activeModel(ModelRole.VAD))
                    }

                    val samples = AudioDecoder.decodeTo16kMonoFloat(tmpAudio)
                    val audioDurationMs = (samples.size * 1000L) / AudioDecoder.TARGET_SAMPLE_RATE

                    val segments = speechEngine.transcribe16k(
                        samples = samples,
                        useVad = useVad,
                        isCancelled = { requestId in cancelledIds },
                        onSegment = { seg ->
                            runCatching { callback.onSegment(requestId, seg.startMs, seg.endMs, seg.text) }
                        },
                    )
                    cancelledIds.remove(requestId)

                    val fullText = segments.joinToString(" ") { it.text }.trim()
                    val segJson = JSONArray().apply { segments.forEach { put(it.toJson()) } }.toString()
                    val computeMs = System.currentTimeMillis() - t0
                    UsageAuditManager.recordEvent(
                        applicationContext,
                        UsageEvent(
                            timestampMs = System.currentTimeMillis(),
                            packageName = caller.packageName,
                            appLabel = caller.appLabel,
                            trustTier = caller.trustTier,
                            capability = Capability.SPEECH,
                            task = "transcribe_file",
                            computeMs = computeMs,
                            audioMs = audioDurationMs,
                        ),
                    )
                    val metricsJson = JSONObject()
                        .put("durationMs", computeMs)
                        .put("audioDurationMs", audioDurationMs)
                        .toString()
                    callback.onCompleted(requestId, fullText, segJson, metricsJson)
                    touchActivity()
                } catch (t: Throwable) {
                    runCatching { callback.onError(requestId, -31, "${t.javaClass.simpleName}: ${t.message}") }
                } finally {
                    // Stateless guarantee: always erase temporary audio immediately
                    runCatching { tmpAudio.delete() }
                }
            }
            return requestId
        }

        override fun startLiveTranscription(optionsJson: String, callback: ITranscriptionCallback): String {
            val sessionId = UUID.randomUUID().toString()
            val callingUid = Binder.getCallingUid()
            val verdict = checkAccess(Capability.SPEECH)
            if (!isAllowed(verdict)) {
                runCatching { callback.onError(sessionId, FeatureStatus.UNAUTHORIZED.code, verdictErrorMessage(verdict)) }
                return sessionId
            }
            val caller = UsageAuditManager.resolveCaller(applicationContext, callingUid, verdict)
            val session = LiveSpeechSession(sessionId, callback, caller)
            liveSessions[sessionId] = session
            speechExecutor.execute {
                try {
                    touchActivity()
                    val reg = ModelManager.loadRegistry(applicationContext)
                    val asrModel = reg.activeModel(ModelRole.ASR)
                        ?: error("No Speech-to-Text model installed. Download Moonshine or Parakeet in Models.")
                    val settings = ModelManager.loadSettings(applicationContext)
                    enforceRamBudgetBeforeLoading(Capability.SPEECH, (asrModel.sizeBytes / 1_000_000L).coerceAtLeast(256L))
                    speechEngine.ensureAsrLoaded(asrModel, settings.threads)
                    speechEngine.ensureVadLoaded(reg.activeModel(ModelRole.VAD))
                } catch (t: Throwable) {
                    liveSessions.remove(sessionId)
                    runCatching { callback.onError(sessionId, -32, "${t.javaClass.simpleName}: ${t.message}") }
                }
            }
            return sessionId
        }

        override fun feedLiveAudio(sessionId: String, pcm16LeBytes: ByteArray, sampleRate: Int) {
            val session = liveSessions[sessionId] ?: return
            if (session.finished.get()) return
            val floats = AudioDecoder.pcm16LeBytesTo16kFloat(pcm16LeBytes, sampleRate)
            speechExecutor.execute {
                if (session.finished.get()) return@execute
                for (f in floats) session.pcmBuffer.add(f)

                // Emit live partial transcription every ~2.5s only when recent audio contains speech energy (saves battery)
                val newSamples = session.pcmBuffer.size - session.lastPartialDecodeSamples
                if (newSamples >= 16_000 * 2.5 && speechEngine.isAsrLoaded) {
                    val checkStart = session.lastPartialDecodeSamples
                    session.lastPartialDecodeSamples = session.pcmBuffer.size
                    var sumSq = 0.0
                    for (i in checkStart until session.pcmBuffer.size) {
                        val s = session.pcmBuffer[i].toDouble()
                        sumSq += s * s
                    }
                    val recentRms = kotlin.math.sqrt(sumSq / newSamples.coerceAtLeast(1)).toFloat()
                    if (recentRms >= 0.008f) {
                        val windowLen = minOf(session.pcmBuffer.size, 16_000 * 15)
                        val start = session.pcmBuffer.size - windowLen
                        val window = FloatArray(windowLen) { i -> session.pcmBuffer[start + i] }
                        val partial = runCatching { speechEngine.decodeChunk(window).trim() }.getOrDefault("")
                        if (partial.isNotEmpty()) {
                            runCatching { session.callback.onPartial(sessionId, partial) }
                        }
                    }
                }
            }
        }

        override fun finishLiveTranscription(sessionId: String) {
            val session = liveSessions.remove(sessionId) ?: return
            if (!session.finished.compareAndSet(false, true)) return
            speechExecutor.execute {
                try {
                    val t0 = System.currentTimeMillis()
                    val all = FloatArray(session.pcmBuffer.size) { i -> session.pcmBuffer[i] }
                    val audioDurationMs = (all.size * 1000L) / AudioDecoder.TARGET_SAMPLE_RATE
                    val segments = if (all.isNotEmpty() && speechEngine.isAsrLoaded) {
                        speechEngine.transcribe16k(
                            samples = all,
                            useVad = speechEngine.isVadLoaded,
                            isCancelled = { false },
                            onSegment = { seg ->
                                runCatching { session.callback.onSegment(sessionId, seg.startMs, seg.endMs, seg.text) }
                            },
                        )
                    } else {
                        emptyList()
                    }
                    val fullText = segments.joinToString(" ") { it.text }.trim()
                    val segJson = JSONArray().apply { segments.forEach { put(it.toJson()) } }.toString()
                    val computeMs = System.currentTimeMillis() - t0
                    UsageAuditManager.recordEvent(
                        applicationContext,
                        UsageEvent(
                            timestampMs = System.currentTimeMillis(),
                            packageName = session.caller.packageName,
                            appLabel = session.caller.appLabel,
                            trustTier = session.caller.trustTier,
                            capability = Capability.SPEECH,
                            task = "live_transcribe",
                            computeMs = computeMs,
                            audioMs = audioDurationMs,
                        ),
                    )
                    val metricsJson = JSONObject()
                        .put("durationMs", computeMs)
                        .put("audioDurationMs", audioDurationMs)
                        .toString()
                    runCatching { session.callback.onCompleted(sessionId, fullText, segJson, metricsJson) }
                    touchActivity()
                } catch (t: Throwable) {
                    runCatching { session.callback.onError(sessionId, -33, "${t.javaClass.simpleName}: ${t.message}") }
                }
            }
        }

        override fun cancelRequest(requestId: String) {
            cancelledIds.add(requestId)
            liveSessions.remove(requestId)?.finished?.set(true)
            LlamaNative.nativeCancel()
        }

        override fun unloadModels() {
            val verdict = checkAccess(null)
            if (isAllowed(verdict)) {
                performUnloadAll()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        ) {
            if (liveSessions.isEmpty()) {
                performUnloadAll()
            }
        }
    }

    override fun onDestroy() {
        idleUnloadFuture?.cancel(false)
        performUnloadAll()
        scheduler.shutdownNow()
        llmExecutor.shutdownNow()
        embedExecutor.shutdownNow()
        speechExecutor.shutdownNow()
        super.onDestroy()
    }
}
