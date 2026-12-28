package com.localcore.app.models

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Multi-process-safe (atomic file-backed) manager for local models, SHA-256 verification,
 * tar.bz2 extraction, active slot assignments, and engine settings.
 */
object ModelManager {
    private fun stateDir(context: Context): File =
        File(context.applicationContext.filesDir, "localcore_state").apply { mkdirs() }

    fun modelsDir(context: Context): File =
        File(context.applicationContext.filesDir, "localcore_models").apply { mkdirs() }

    private fun registryFile(context: Context): File = File(stateDir(context), "models_registry.json")
    private fun settingsFile(context: Context): File = File(stateDir(context), "engine_settings.json")

    data class RegistrySnapshot(
        val installed: List<InstalledModel>,
        val activeByRole: Map<ModelRole, String>,
    ) {
        fun activeModel(role: ModelRole): InstalledModel? {
            val activeId = activeByRole[role]
            return installed.firstOrNull { it.id == activeId && File(it.localPath).exists() }
                ?: installed.firstOrNull { it.role == role && File(it.localPath).exists() }
        }

        val totalDiskBytes: Long
            get() = installed.sumOf { it.sizeBytes }
    }

    @Synchronized
    fun loadRegistry(context: Context): RegistrySnapshot {
        val file = registryFile(context)
        if (!file.isFile) return RegistrySnapshot(emptyList(), emptyMap())
        return runCatching {
            val js = JSONObject(file.readText())
            val arr = js.optJSONArray("installed") ?: JSONArray()
            val list = buildList {
                for (i in 0 until arr.length()) {
                    val m = InstalledModel.fromJson(arr.getJSONObject(i))
                    if (m != null && File(m.localPath).exists()) add(m)
                }
            }
            val activeObj = js.optJSONObject("active") ?: JSONObject()
            val active = mutableMapOf<ModelRole, String>()
            for (role in ModelRole.entries) {
                val id = activeObj.optString(role.wireName)
                if (id.isNotBlank() && list.any { it.id == id }) {
                    active[role] = id
                }
            }
            RegistrySnapshot(list, active)
        }.getOrDefault(RegistrySnapshot(emptyList(), emptyMap()))
    }

    @Synchronized
    private fun saveRegistry(context: Context, snapshot: RegistrySnapshot) {
        val js = JSONObject().apply {
            put("installed", JSONArray().apply { snapshot.installed.forEach { put(it.toJson()) } })
            put("active", JSONObject().apply {
                snapshot.activeByRole.forEach { (role, id) -> put(role.wireName, id) }
            })
        }
        atomicWriteText(registryFile(context), js.toString(2))
    }

    @Synchronized
    fun loadSettings(context: Context): EngineSettings {
        val file = settingsFile(context)
        if (!file.isFile) return EngineSettings()
        return runCatching { EngineSettings.fromJson(JSONObject(file.readText())) }
            .getOrDefault(EngineSettings())
    }

    @Synchronized
    fun saveSettings(context: Context, settings: EngineSettings) {
        atomicWriteText(settingsFile(context), settings.toJson().toString(2))
    }

    @Synchronized
    fun setActiveModel(context: Context, role: ModelRole, modelId: String?) {
        val snap = loadRegistry(context)
        val nextActive = snap.activeByRole.toMutableMap()
        if (modelId == null) {
            nextActive.remove(role)
        } else if (snap.installed.any { it.id == modelId && it.role == role }) {
            nextActive[role] = modelId
        }
        saveRegistry(context, snap.copy(activeByRole = nextActive))
    }

    @Synchronized
    fun deleteModel(context: Context, modelId: String) {
        val snap = loadRegistry(context)
        val target = snap.installed.firstOrNull { it.id == modelId } ?: return
        runCatching { File(target.localPath).deleteRecursively() }
        val remaining = snap.installed.filterNot { it.id == modelId }
        val nextActive = snap.activeByRole.toMutableMap()
        if (nextActive[target.role] == modelId) {
            val replacement = remaining.firstOrNull { it.role == target.role }?.id
            if (replacement != null) nextActive[target.role] = replacement else nextActive.remove(target.role)
        }
        saveRegistry(context, RegistrySnapshot(remaining, nextActive))
    }

    fun downloadCatalogModel(
        context: Context,
        entry: CatalogModel,
        onProgress: (fraction: Float, statusText: String) -> Unit,
    ): Result<InstalledModel> = runCatching {
        val dir = modelsDir(context)
        val tmpFile = File(dir, "${entry.fileName}.part")
        val digest = MessageDigest.getInstance("SHA-256")

        onProgress(0f, "Connecting…")
        val conn = (URL(entry.url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 20_000
            readTimeout = 45_000
            setRequestProperty("User-Agent", "LocalCore/0.1.0")
        }
        try {
            conn.connect()
            if (conn.responseCode !in 200..299) {
                error("HTTP ${conn.responseCode}: ${conn.responseMessage}")
            }
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: entry.sizeBytes
            conn.inputStream.use { inp ->
                tmpFile.outputStream().use { out ->
                    val buf = ByteArray(128 * 1024)
                    var done = 0L
                    var lastReport = 0L
                    while (true) {
                        val n = inp.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        done += n
                        val now = System.currentTimeMillis()
                        if (now - lastReport > 150L) {
                            lastReport = now
                            val frac = (done.toFloat() / total.coerceAtLeast(1L).toFloat()).coerceIn(0f, 0.96f)
                            onProgress(frac, "Downloading ${formatSize(done)} / ${formatSize(total)}")
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            runCatching { tmpFile.delete() }
            throw t
        } finally {
            conn.disconnect()
        }

        onProgress(0.97f, "Verifying SHA-256…")
        val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
        if (!actualSha.equals(entry.sha256, ignoreCase = true)) {
            runCatching { tmpFile.delete() }
            error("SHA-256 mismatch! Expected ${entry.sha256.take(12)}…, got ${actualSha.take(12)}…")
        }

        val finalPath: File
        val finalSize: Long
        if (entry.isTarBz2) {
            onProgress(0.98f, "Extracting archive…")
            val extractDir = File(dir, entry.id)
            if (extractDir.exists()) extractDir.deleteRecursively()
            extractDir.mkdirs()
            extractTarBz2Safe(tmpFile, extractDir)
            tmpFile.delete()
            finalPath = extractDir
            finalSize = dirSizeBytes(extractDir)
        } else {
            val dest = File(dir, entry.fileName)
            if (dest.exists()) dest.delete()
            if (!tmpFile.renameTo(dest)) {
                tmpFile.copyTo(dest, overwrite = true)
                tmpFile.delete()
            }
            finalPath = dest
            finalSize = dest.length()
        }

        val installed = InstalledModel(
            id = entry.id,
            name = entry.name,
            role = entry.role,
            localPath = finalPath.absolutePath,
            sizeBytes = finalSize,
            sha256Verified = true,
            asrFormat = entry.asrFormat,
            pairedLlmId = entry.pairedLlmId,
        )
        registerInstalled(context, installed, activate = true)
        onProgress(1f, "Verified & Ready")
        installed
    }

    fun importLocalFile(
        context: Context,
        uri: Uri,
        role: ModelRole,
        asrFormat: AsrFormat = AsrFormat.NONE,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<InstalledModel> = runCatching {
        val rawName = resolveDisplayName(context, uri) ?: "imported_${System.currentTimeMillis()}"
        val safeName = rawName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val id = "local_${safeName.substringBeforeLast('.').lowercase().take(36)}"
        val dir = modelsDir(context)
        val isArchive = safeName.endsWith(".tar.bz2", ignoreCase = true) || safeName.endsWith(".tbz2", ignoreCase = true)
        val tmpFile = File(dir, "$safeName.part")

        onProgress(0.1f, "Copying $safeName…")
        context.contentResolver.openInputStream(uri)?.use { inp ->
            tmpFile.outputStream().use { out -> inp.copyTo(out, 128 * 1024) }
        } ?: error("Could not read selected file")

        val finalPath: File
        val finalSize: Long
        if (isArchive) {
            onProgress(0.75f, "Extracting $safeName…")
            val extractDir = File(dir, id)
            if (extractDir.exists()) extractDir.deleteRecursively()
            extractDir.mkdirs()
            extractTarBz2Safe(tmpFile, extractDir)
            tmpFile.delete()
            finalPath = extractDir
            finalSize = dirSizeBytes(extractDir)
        } else {
            val dest = File(dir, safeName)
            if (dest.exists()) dest.delete()
            if (!tmpFile.renameTo(dest)) {
                tmpFile.copyTo(dest, overwrite = true)
                tmpFile.delete()
            }
            finalPath = dest
            finalSize = dest.length()
        }

        val installed = InstalledModel(
            id = id,
            name = rawName.substringBeforeLast('.'),
            role = role,
            localPath = finalPath.absolutePath,
            sizeBytes = finalSize,
            sha256Verified = false,
            asrFormat = asrFormat,
        )
        registerInstalled(context, installed, activate = true)
        onProgress(1f, "Imported")
        installed
    }

    @Synchronized
    private fun registerInstalled(context: Context, model: InstalledModel, activate: Boolean) {
        val snap = loadRegistry(context)
        val updatedList = snap.installed.filterNot { it.id == model.id } + model
        val updatedActive = snap.activeByRole.toMutableMap()
        if (activate || model.role !in updatedActive) {
            updatedActive[model.role] = model.id
        }
        saveRegistry(context, RegistrySnapshot(updatedList, updatedActive))
    }

    fun extractTarBz2Safe(archiveFile: File, destDir: File) {
        val canonicalDest = destDir.canonicalFile
        FileInputStream(archiveFile).use { fis ->
            BufferedInputStream(fis).use { bis ->
                BZip2CompressorInputStream(bis).use { bzIn ->
                    TarArchiveInputStream(bzIn).use { tarIn ->
                        while (true) {
                            val entry = tarIn.nextEntry ?: break
                            val outFile = File(canonicalDest, entry.name).canonicalFile
                            if (!outFile.path.startsWith(canonicalDest.path + File.separator)) {
                                error("Blocked path traversal in archive: ${entry.name}")
                            }
                            if (entry.isDirectory) {
                                outFile.mkdirs()
                            } else {
                                outFile.parentFile?.mkdirs()
                                outFile.outputStream().use { out ->
                                    tarIn.copyTo(out, 64 * 1024)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    private fun dirSizeBytes(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        return file.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    fun formatSize(bytes: Long): String = when {
        bytes >= 1_000_000_000L -> "%.2f GB".format(bytes / 1_000_000_000.0)
        bytes >= 1_000_000L -> "%.1f MB".format(bytes / 1_000_000.0)
        bytes >= 1_000L -> "%.0f KB".format(bytes / 1_000.0)
        else -> "$bytes B"
    }

    internal fun atomicWriteText(target: File, text: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }
}
