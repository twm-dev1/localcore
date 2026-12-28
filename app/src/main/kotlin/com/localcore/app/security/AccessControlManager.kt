package com.localcore.app.security

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import com.localcore.app.models.ModelManager
import com.localcore.sdk.Capability
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

enum class AccessVerdict {
    ALLOWED_SELF,
    ALLOWED_SUITE_SIGNATURE,
    ALLOWED_CERT_PINNED,
    PENDING_APPROVAL,
    DENIED_CAPABILITY,
    DENIED_CERT_MISMATCH,
    DENIED_UNKNOWN,
}

data class ClientAppPolicy(
    val packageName: String,
    val label: String,
    val certSha256: String,
    val approved: Boolean,
    val allowedCapabilities: Set<Capability>,
    val firstSeenMs: Long,
    val lastSeenMs: Long,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("packageName", packageName)
        .put("label", label)
        .put("certSha256", certSha256)
        .put("approved", approved)
        .put("allowedCapabilities", JSONArray().apply { allowedCapabilities.forEach { put(it.wireName) } })
        .put("firstSeenMs", firstSeenMs)
        .put("lastSeenMs", lastSeenMs)

    companion object {
        fun fromJson(obj: JSONObject): ClientAppPolicy {
            val arr = obj.optJSONArray("allowedCapabilities") ?: JSONArray()
            val caps = buildSet {
                for (i in 0 until arr.length()) {
                    Capability.fromWire(arr.getString(i))?.let { add(it) }
                }
            }
            return ClientAppPolicy(
                packageName = obj.optString("packageName"),
                label = obj.optString("label"),
                certSha256 = obj.optString("certSha256"),
                approved = obj.optBoolean("approved", false),
                allowedCapabilities = caps,
                firstSeenMs = obj.optLong("firstSeenMs", 0L),
                lastSeenMs = obj.optLong("lastSeenMs", 0L),
            )
        }
    }
}

/**
 * Pure policy evaluator (unit-testable on JVM) + Android Binder UID/Certificate verifier.
 */
object AccessPolicyEvaluator {
    fun evaluate(
        isSelf: Boolean,
        selfCertSha256: String?,
        callerCertSha256: String?,
        existingPolicy: ClientAppPolicy?,
        requestedCapability: Capability?,
    ): AccessVerdict {
        if (isSelf) return AccessVerdict.ALLOWED_SELF
        if (callerCertSha256.isNullOrBlank()) return AccessVerdict.DENIED_UNKNOWN

        // Auto-trust any app in our own suite signed with the shared localcore-suite release key
        if (!selfCertSha256.isNullOrBlank() && selfCertSha256.equals(callerCertSha256, ignoreCase = true)) {
            return AccessVerdict.ALLOWED_SUITE_SIGNATURE
        }

        if (existingPolicy == null) {
            return AccessVerdict.PENDING_APPROVAL
        }

        // Cert-pinning check: reject if a package was swapped with a different signing certificate
        if (!existingPolicy.certSha256.equals(callerCertSha256, ignoreCase = true)) {
            return AccessVerdict.DENIED_CERT_MISMATCH
        }

        if (!existingPolicy.approved) {
            return AccessVerdict.PENDING_APPROVAL
        }

        if (requestedCapability != null && requestedCapability !in existingPolicy.allowedCapabilities) {
            return AccessVerdict.DENIED_CAPABILITY
        }

        return AccessVerdict.ALLOWED_CERT_PINNED
    }
}

object AccessControlManager {
    private fun policyFile(context: Context): File =
        File(File(context.applicationContext.filesDir, "localcore_state").apply { mkdirs() }, "access_control.json")

    fun getSelfCertSha256(context: Context): String? =
        queryCertSha256(context.packageManager, context.packageName)

    fun formatFingerprint(hex: String): String =
        hex.uppercase().chunked(2).joinToString(":")

    @Synchronized
    fun listPolicies(context: Context): List<ClientAppPolicy> {
        val file = policyFile(context)
        if (!file.isFile) return emptyList()
        return runCatching {
            val arr = JSONArray(file.readText())
            buildList {
                for (i in 0 until arr.length()) {
                    add(ClientAppPolicy.fromJson(arr.getJSONObject(i)))
                }
            }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    private fun savePolicies(context: Context, list: List<ClientAppPolicy>) {
        val arr = JSONArray().apply { list.forEach { put(it.toJson()) } }
        ModelManager.atomicWriteText(policyFile(context), arr.toString(2))
    }

    @Synchronized
    fun authorizeCaller(
        context: Context,
        callingUid: Int,
        capability: Capability?,
    ): AccessVerdict {
        if (callingUid == Process.myUid()) return AccessVerdict.ALLOWED_SELF

        val pm = context.packageManager
        val pkg = pm.getPackagesForUid(callingUid)?.firstOrNull() ?: return AccessVerdict.DENIED_UNKNOWN
        val callerCert = queryCertSha256(pm, pkg) ?: return AccessVerdict.DENIED_UNKNOWN
        val selfCert = getSelfCertSha256(context)

        val policies = listPolicies(context)
        val existing = policies.firstOrNull { it.packageName == pkg }
        val verdict = AccessPolicyEvaluator.evaluate(
            isSelf = false,
            selfCertSha256 = selfCert,
            callerCertSha256 = callerCert,
            existingPolicy = existing,
            requestedCapability = capability,
        )

        val now = System.currentTimeMillis()
        if (verdict == AccessVerdict.PENDING_APPROVAL && existing == null) {
            val label = runCatching {
                val ai = pm.getApplicationInfo(pkg, 0)
                pm.getApplicationLabel(ai).toString()
            }.getOrDefault(pkg)
            val pending = ClientAppPolicy(
                packageName = pkg,
                label = label,
                certSha256 = callerCert,
                approved = false,
                allowedCapabilities = Capability.entries.toSet(),
                firstSeenMs = now,
                lastSeenMs = now,
            )
            savePolicies(context, policies + pending)
        } else if (existing != null && verdict == AccessVerdict.ALLOWED_CERT_PINNED) {
            val updated = policies.map {
                if (it.packageName == pkg) it.copy(lastSeenMs = now) else it
            }
            savePolicies(context, updated)
        }

        return verdict
    }

    @Synchronized
    fun approveApp(
        context: Context,
        packageName: String,
        capabilities: Set<Capability> = Capability.entries.toSet(),
    ) {
        val updated = listPolicies(context).map {
            if (it.packageName == packageName) {
                it.copy(approved = true, allowedCapabilities = capabilities, lastSeenMs = System.currentTimeMillis())
            } else {
                it
            }
        }
        savePolicies(context, updated)
    }

    @Synchronized
    fun toggleCapability(context: Context, packageName: String, capability: Capability) {
        val updated = listPolicies(context).map {
            if (it.packageName == packageName) {
                val next = it.allowedCapabilities.toMutableSet()
                if (capability in next) next.remove(capability) else next.add(capability)
                it.copy(allowedCapabilities = next)
            } else {
                it
            }
        }
        savePolicies(context, updated)
    }

    @Synchronized
    fun removeApp(context: Context, packageName: String) {
        val updated = listPolicies(context).filterNot { it.packageName == packageName }
        savePolicies(context, updated)
    }

    fun queryCertSha256(pm: PackageManager, packageName: String): String? = runCatching {
        val pi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(
                packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
            )
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        }
        val si = pi.signingInfo ?: return null
        val sigs = if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
        val raw = sigs?.firstOrNull()?.toByteArray() ?: return null
        MessageDigest.getInstance("SHA-256").digest(raw).joinToString("") { "%02x".format(it) }
    }.getOrNull()
}
