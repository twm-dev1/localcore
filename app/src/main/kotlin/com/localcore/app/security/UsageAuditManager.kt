package com.localcore.app.security

import android.content.Context
import android.os.Process
import com.localcore.app.models.ModelManager
import com.localcore.sdk.Capability
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class UsageEvent(
    val timestampMs: Long,
    val packageName: String,
    val appLabel: String,
    val trustTier: String, // "SELF", "SUITE", "CERT_PINNED"
    val capability: Capability,
    val task: String,
    val computeMs: Long,
    val tokensGenerated: Int = 0,
    val audioMs: Long = 0L,
    val itemCount: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("timestampMs", timestampMs)
        .put("packageName", packageName)
        .put("appLabel", appLabel)
        .put("trustTier", trustTier)
        .put("capability", capability.wireName)
        .put("task", task)
        .put("computeMs", computeMs)
        .put("tokensGenerated", tokensGenerated)
        .put("audioMs", audioMs)
        .put("itemCount", itemCount)

    companion object {
        fun fromJson(o: JSONObject): UsageEvent? {
            val cap = Capability.fromWire(o.optString("capability")) ?: return null
            return UsageEvent(
                timestampMs = o.optLong("timestampMs", 0L),
                packageName = o.optString("packageName"),
                appLabel = o.optString("appLabel"),
                trustTier = o.optString("trustTier", "SUITE"),
                capability = cap,
                task = o.optString("task"),
                computeMs = o.optLong("computeMs", 0L),
                tokensGenerated = o.optInt("tokensGenerated", 0),
                audioMs = o.optLong("audioMs", 0L),
                itemCount = o.optInt("itemCount", 0),
            )
        }
    }
}

data class AppUsageSummary(
    val packageName: String,
    val appLabel: String,
    val trustTier: String,
    val totalRequests: Int,
    val textRequests: Int,
    val speechRequests: Int,
    val visionRequests: Int,
    val embedRequests: Int,
    val totalTokens: Long,
    val totalAudioMs: Long,
    val totalComputeMs: Long,
    val lastUsedMs: Long,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("packageName", packageName)
        .put("appLabel", appLabel)
        .put("trustTier", trustTier)
        .put("totalRequests", totalRequests)
        .put("textRequests", textRequests)
        .put("speechRequests", speechRequests)
        .put("visionRequests", visionRequests)
        .put("embedRequests", embedRequests)
        .put("totalTokens", totalTokens)
        .put("totalAudioMs", totalAudioMs)
        .put("totalComputeMs", totalComputeMs)
        .put("lastUsedMs", lastUsedMs)

    companion object {
        fun fromJson(o: JSONObject): AppUsageSummary = AppUsageSummary(
            packageName = o.optString("packageName"),
            appLabel = o.optString("appLabel"),
            trustTier = o.optString("trustTier", "SUITE"),
            totalRequests = o.optInt("totalRequests", 0),
            textRequests = o.optInt("textRequests", 0),
            speechRequests = o.optInt("speechRequests", 0),
            visionRequests = o.optInt("visionRequests", 0),
            embedRequests = o.optInt("embedRequests", 0),
            totalTokens = o.optLong("totalTokens", 0L),
            totalAudioMs = o.optLong("totalAudioMs", 0L),
            totalComputeMs = o.optLong("totalComputeMs", 0L),
            lastUsedMs = o.optLong("lastUsedMs", 0L),
        )
    }
}

data class UsageAuditSnapshot(
    val appSummaries: List<AppUsageSummary> = emptyList(),
    val recentEvents: List<UsageEvent> = emptyList(),
)

/**
 * Privacy-safe metadata-only usage audit store (multi-process safe via atomic JSON writes).
 * Records ONLY caller identity, capability, task name, and compute/token/audio counts.
 * NEVER logs prompts, responses, audio content, images, or embeddings.
 */
object UsageAuditManager {
    private const val MAX_RECENT_EVENTS = 60

    private fun auditFile(context: Context): File =
        File(File(context.applicationContext.filesDir, "localcore_state").apply { mkdirs() }, "usage_audit.json")

    data class CallerIdentity(
        val packageName: String,
        val appLabel: String,
        val trustTier: String,
    )

    fun resolveCaller(context: Context, callingUid: Int, verdict: AccessVerdict): CallerIdentity {
        if (callingUid == Process.myUid()) {
            return CallerIdentity(context.packageName, "LocalCore Playground", "SELF")
        }
        val pm = context.packageManager
        val pkg = pm.getPackagesForUid(callingUid)?.firstOrNull() ?: "uid:$callingUid"
        val label = runCatching {
            val ai = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(ai).toString()
        }.getOrDefault(pkg)
        val tier = when (verdict) {
            AccessVerdict.ALLOWED_SUITE_SIGNATURE -> "SUITE"
            AccessVerdict.ALLOWED_CERT_PINNED -> "CERT_PINNED"
            else -> "SELF"
        }
        return CallerIdentity(pkg, label, tier)
    }

    @Synchronized
    fun loadSnapshot(context: Context): UsageAuditSnapshot {
        val f = auditFile(context)
        if (!f.isFile) return UsageAuditSnapshot()
        return runCatching {
            val js = JSONObject(f.readText())
            val sumArr = js.optJSONArray("summaries") ?: JSONArray()
            val sums = buildList {
                for (i in 0 until sumArr.length()) add(AppUsageSummary.fromJson(sumArr.getJSONObject(i)))
            }.sortedByDescending { it.lastUsedMs }

            val evArr = js.optJSONArray("recentEvents") ?: JSONArray()
            val evs = buildList {
                for (i in 0 until evArr.length()) {
                    UsageEvent.fromJson(evArr.getJSONObject(i))?.let { add(it) }
                }
            }
            UsageAuditSnapshot(sums, evs)
        }.getOrDefault(UsageAuditSnapshot())
    }

    @Synchronized
    fun recordEvent(context: Context, event: UsageEvent) {
        val current = loadSnapshot(context)
        val next = applyEvent(current, event)
        saveSnapshot(context, next)
    }

    @Synchronized
    fun clear(context: Context) {
        saveSnapshot(context, UsageAuditSnapshot())
    }

    internal fun applyEvent(current: UsageAuditSnapshot, event: UsageEvent): UsageAuditSnapshot {
        val byPkg = current.appSummaries.associateBy { it.packageName }.toMutableMap()
        val prev = byPkg[event.packageName]
        val updatedSummary = AppUsageSummary(
            packageName = event.packageName,
            appLabel = event.appLabel,
            trustTier = event.trustTier,
            totalRequests = (prev?.totalRequests ?: 0) + 1,
            textRequests = (prev?.textRequests ?: 0) + if (event.capability == Capability.TEXT) 1 else 0,
            speechRequests = (prev?.speechRequests ?: 0) + if (event.capability == Capability.SPEECH) 1 else 0,
            visionRequests = (prev?.visionRequests ?: 0) + if (event.capability == Capability.VISION) 1 else 0,
            embedRequests = (prev?.embedRequests ?: 0) + if (event.capability == Capability.EMBEDDINGS) 1 else 0,
            totalTokens = (prev?.totalTokens ?: 0L) + event.tokensGenerated,
            totalAudioMs = (prev?.totalAudioMs ?: 0L) + event.audioMs,
            totalComputeMs = (prev?.totalComputeMs ?: 0L) + event.computeMs,
            lastUsedMs = maxOf(prev?.lastUsedMs ?: 0L, event.timestampMs),
        )
        byPkg[event.packageName] = updatedSummary

        val nextEvents = (listOf(event) + current.recentEvents).take(MAX_RECENT_EVENTS)
        return UsageAuditSnapshot(
            appSummaries = byPkg.values.sortedByDescending { it.lastUsedMs },
            recentEvents = nextEvents,
        )
    }

    private fun saveSnapshot(context: Context, snap: UsageAuditSnapshot) {
        val js = JSONObject()
            .put("summaries", JSONArray().apply { snap.appSummaries.forEach { put(it.toJson()) } })
            .put("recentEvents", JSONArray().apply { snap.recentEvents.forEach { put(it.toJson()) } })
        ModelManager.atomicWriteText(auditFile(context), js.toString(2))
    }
}
