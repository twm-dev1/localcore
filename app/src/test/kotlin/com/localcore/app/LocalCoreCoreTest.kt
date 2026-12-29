package com.localcore.app

import com.localcore.app.engine.AudioDecoder
import com.localcore.app.engine.ModelRouter
import com.localcore.app.engine.SherpaSpeechEngine
import com.localcore.app.engine.TaskPromptBuilder
import com.localcore.app.models.AsrFormat
import java.io.File
import com.localcore.app.models.InstalledModel
import com.localcore.app.models.ModelCatalog
import com.localcore.app.models.ModelManager
import com.localcore.app.models.ModelRole
import com.localcore.app.security.AccessPolicyEvaluator
import com.localcore.app.security.AccessVerdict
import com.localcore.app.security.ClientAppPolicy
import com.localcore.app.security.UsageAuditManager
import com.localcore.app.security.UsageAuditSnapshot
import com.localcore.app.security.UsageEvent
import com.localcore.sdk.Capability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalCoreCoreTest {
    private val selfCert = "1a62618f6d683287c3cbf841e8dec8e561e089665dfe670873efe8eb6a2d2538"
    private val otherCert = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
    private val attackerCert = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"

    @Test
    fun accessPolicyAutoTrustsSelfAndSuiteSignature() {
        assertEquals(
            AccessVerdict.ALLOWED_SELF,
            AccessPolicyEvaluator.evaluate(true, selfCert, null, null, Capability.TEXT),
        )
        assertEquals(
            AccessVerdict.ALLOWED_SUITE_SIGNATURE,
            AccessPolicyEvaluator.evaluate(false, selfCert, selfCert.uppercase(), null, Capability.SPEECH),
        )
    }

    @Test
    fun accessPolicyEnforcesCertPinningAndCapabilities() {
        // Unknown third-party app becomes PENDING_APPROVAL
        assertEquals(
            AccessVerdict.PENDING_APPROVAL,
            AccessPolicyEvaluator.evaluate(false, selfCert, otherCert, null, Capability.TEXT),
        )

        val approvedPolicy = ClientAppPolicy(
            packageName = "org.example.notes",
            label = "Example Notes",
            certSha256 = otherCert,
            approved = true,
            allowedCapabilities = setOf(Capability.TEXT, Capability.EMBEDDINGS),
            firstSeenMs = 1L,
            lastSeenMs = 1L,
        )

        assertEquals(
            AccessVerdict.ALLOWED_CERT_PINNED,
            AccessPolicyEvaluator.evaluate(false, selfCert, otherCert, approvedPolicy, Capability.TEXT),
        )
        assertEquals(
            AccessVerdict.DENIED_CAPABILITY,
            AccessPolicyEvaluator.evaluate(false, selfCert, otherCert, approvedPolicy, Capability.SPEECH),
        )
        // Swapped signing certificate must be rejected
        assertEquals(
            AccessVerdict.DENIED_CERT_MISMATCH,
            AccessPolicyEvaluator.evaluate(false, selfCert, attackerCert, approvedPolicy, Capability.TEXT),
        )
    }

    @Test
    fun audioLinearResamplerPreservesDurationAndBounds() {
        val input48k = FloatArray(48_000) { i -> i / 48_000f }
        val out16k = AudioDecoder.resampleLinear(input48k, 48_000, 16_000)
        assertEquals(16_000, out16k.size)
        assertEquals(0.0f, out16k.first(), 1e-4f)
        assertTrue(out16k.last() > 0.99f)
    }

    @Test
    fun catalogCoversAllRolesWithValidSha256() {
        val shaRegex = Regex("^[0-9a-f]{64}$")
        for (role in ModelRole.entries) {
            assertTrue("Missing catalog model for $role", ModelCatalog.entries.any { it.role == role })
        }
        for (entry in ModelCatalog.entries) {
            assertTrue("Invalid SHA-256 for ${entry.id}", shaRegex.matches(entry.sha256))
            assertTrue("Invalid HTTPS URL for ${entry.id}", entry.url.startsWith("https://"))
        }
        assertEquals("2.49 GB", ModelManager.formatSize(2_489_757_856L))
    }

    @Test
    fun modelRouterAutoSelectsCompatibleVisionLlm() {
        val qwen = InstalledModel("qwen3-1.7b-q4_0", "Qwen3", ModelRole.LLM, "/qwen", 1000L, true)
        val gemma4b = InstalledModel("gemma-3-4b-q4_0", "Gemma 3 4B", ModelRole.LLM, "/gemma", 2000L, true)
        val mmproj = InstalledModel("gemma-3-4b-mmproj", "Vision", ModelRole.VISION_MMPROJ, "/mm", 800L, true, pairedLlmId = "gemma-3-4b")

        // Even when default LLM is Qwen3 (text-only), Vision auto-routes to Gemma 3 4B + mmproj
        val pair = ModelRouter.resolveVisionPair(
            installed = listOf(qwen, gemma4b, mmproj),
            defaultLlm = qwen,
            defaultMmproj = mmproj,
        )
        assertNotNull(pair)
        assertEquals("gemma-3-4b-q4_0", pair!!.llm.id)
        assertEquals("gemma-3-4b-mmproj", pair.mmproj.id)
    }

    @Test
    fun usageAuditAggregatesMetadataWithoutContent() {
        var snap = UsageAuditSnapshot()
        snap = UsageAuditManager.applyEvent(
            snap,
            UsageEvent(1000L, "com.localcore.recorder", "LocalRecorder", "SUITE", Capability.SPEECH, "live_transcribe", 1200L, audioMs = 30_000L),
        )
        snap = UsageAuditManager.applyEvent(
            snap,
            UsageEvent(2000L, "com.localcore.recorder", "LocalRecorder", "SUITE", Capability.TEXT, "summarize", 2400L, tokensGenerated = 65),
        )
        assertEquals(1, snap.appSummaries.size)
        val rec = snap.appSummaries.first()
        assertEquals(2, rec.totalRequests)
        assertEquals(1, rec.speechRequests)
        assertEquals(1, rec.textRequests)
        assertEquals(65L, rec.totalTokens)
        assertEquals(30_000L, rec.totalAudioMs)
        assertEquals(2, snap.recentEvents.size)
        assertEquals("summarize", snap.recentEvents.first().task)
    }

    @Test
    fun translatePromptFormatsTranslateGemmaAndRegisterCleanly() {
        val tg = TaskPromptBuilder.buildTranslateMessages(
            input = "Good morning",
            sourceLang = "English",
            targetLang = "Russian",
            register = "formal",
            modelId = "translategemma-4b-q4",
        )
        assertEquals(1, tg.size)
        assertEquals("user", tg[0].role)
        assertTrue(tg[0].content.contains("English (en) to Russian (ru)"))
        assertTrue(tg[0].content.contains("formal"))

        val generic = TaskPromptBuilder.buildTranslateMessages(
            input = "Good morning",
            sourceLang = "English",
            targetLang = "Russian",
            register = "formal",
            modelId = "gemma-3-4b-q4_0",
        )
        assertEquals(2, generic.size)
        assertEquals("system", generic[0].role)
        assertTrue(generic[0].content.contains("formal"))
    }

    @Test
    fun sherpaEngineResolvesMoonshineOrtWeights() {
        val engine = SherpaSpeechEngine()
        val files = listOf(
            File("/tmp/moonshine/encoder_model.ort"),
            File("/tmp/moonshine/decoder_model_merged.ort"),
            File("/tmp/moonshine/tokens.txt"),
        )
        assertEquals(AsrFormat.MOONSHINE, engine.detectAsrFormat(AsrFormat.NONE, files))
        assertEquals("encoder_model.ort", engine.findModelFile(files, "encode")?.name)
        assertEquals("decoder_model_merged.ort", engine.findModelFile(files, "decoder_model_merged", "merged")?.name)
    }

    @Test
    fun calendarExtractorParsesIsoTimestampsCleanly() {
        val ms = CalendarEventExtractor.parseIsoToEpochMs("2026-12-30T19:00")
        assertNotNull(ms)
        val dateOnly = CalendarEventExtractor.parseIsoToEpochMs("2026-12-30")
        assertNotNull(dateOnly)
        assertEquals(null, CalendarEventExtractor.parseIsoToEpochMs("not-a-date"))
    }
}
