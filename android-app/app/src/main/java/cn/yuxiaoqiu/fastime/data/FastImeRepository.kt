package cn.yuxiaoqiu.fastime.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

data class SystemImeState(
    val enabled: Boolean,
    val selected: Boolean,
)

class FastImeRepository(private val context: Context) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    val imeDir: File
        get() = File(context.dataDir, "ime").also { it.mkdirs() }

    private val imePath: String
        get() = imeDir.absolutePath

    fun querySystemImeState(): SystemImeState {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val enabled = imm.enabledInputMethodList.any { it.packageName == context.packageName }
        val current = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        }.getOrNull().orEmpty()
        val selected = current.startsWith("${context.packageName}/")
        return SystemImeState(enabled = enabled, selected = selected)
    }

    suspend fun loadConfig(): HostConfigDto = withContext(Dispatchers.IO) {
        val raw = SettingsBridge.nativeLoadConfig(imePath)
        json.decodeFromString(HostConfigDto.serializer(), raw)
    }

    suspend fun saveConfig(config: HostConfigDto): HostConfigDto = withContext(Dispatchers.IO) {
        val raw = SettingsBridge.nativeSaveConfig(imePath, json.encodeToString(config))
        json.decodeFromString(HostConfigDto.serializer(), raw)
    }

    suspend fun loadAppearance(): AppearancePrefs = withContext(Dispatchers.IO) {
        AppearanceStore.load(imeDir)
    }

    suspend fun saveAppearance(prefs: AppearancePrefs) = withContext(Dispatchers.IO) {
        AppearanceStore.save(imeDir, prefs)
    }

    suspend fun listDicts(): List<DictInfoDto> = withContext(Dispatchers.IO) {
        val raw = SettingsBridge.nativeListDicts(imePath)
        json.decodeFromString(ListSerializer(DictInfoDto.serializer()), raw)
    }

    suspend fun importFromUri(uri: Uri): ImportSummaryDto = withContext(Dispatchers.IO) {
        val displayName = resolveDisplayName(uri) ?: "imported.mdict"
        val staging = File(context.cacheDir, "ime-import").apply { mkdirs() }
        val stagedFile = File(staging, displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_"))
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                stagedFile.outputStream().use { output -> input.copyTo(output) }
            } ?: error("无法读取所选文件")

            val raw = if (displayName.endsWith(".mdict", ignoreCase = true)) {
                SettingsBridge.nativeImportMdict(imePath, stagedFile.absolutePath)
            } else {
                SettingsBridge.nativeImportRime(imePath, stagedFile.absolutePath, "GPL-3.0-only")
            }
            json.decodeFromString(ImportSummaryDto.serializer(), raw)
        } finally {
            stagedFile.delete()
        }
    }

    suspend fun setDictEnabled(file: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        SettingsBridge.nativeSetDictEnabled(imePath, file, enabled)
    }

    suspend fun moveDict(file: String, delta: Int) = withContext(Dispatchers.IO) {
        SettingsBridge.nativeMoveDict(imePath, file, delta)
    }

    suspend fun removeDict(file: String) = withContext(Dispatchers.IO) {
        SettingsBridge.nativeRemoveDict(imePath, file)
    }

    suspend fun listLearned(query: String? = null, limit: Int = 100): LearnedSummaryDto = withContext(Dispatchers.IO) {
        val raw = SettingsBridge.nativeListLearned(imePath, query, limit)
        json.decodeFromString(LearnedSummaryDto.serializer(), raw)
    }

    suspend fun forgetWord(text: String) = withContext(Dispatchers.IO) {
        SettingsBridge.nativeForgetWord(imePath, text)
    }

    suspend fun forgetAll() = withContext(Dispatchers.IO) {
        SettingsBridge.nativeForgetAll(imePath)
    }

    suspend fun hintsStatus(): HintsStatusDto = withContext(Dispatchers.IO) {
        val raw = SettingsBridge.nativeHintsStatus(imePath)
        json.decodeFromString(HintsStatusDto.serializer(), raw)
    }

    suspend fun clearHints() = withContext(Dispatchers.IO) {
        SettingsBridge.nativeClearHints(imePath)
    }

    /**
     * Imports a Meridian or FastIME learn backup (`.zip` containing `manifest.json` +
     * `user*.tsv`, or a single raw `user*.tsv` table) via atomic merge request.
     */
    suspend fun importLearnFromUri(uri: Uri, replace: Boolean): LearnTransferSummaryDto = withContext(Dispatchers.IO) {
        val displayName = resolveDisplayName(uri) ?: "learn.zip"
        val stage = File(context.cacheDir, "learn-import-${System.nanoTime()}").apply { mkdirs() }
        val allowed = setOf("manifest.json", "user.tsv", "user-words.tsv", "user-choices.tsv", "user-ngram.tsv")
        try {
            if (displayName.endsWith(".tsv", ignoreCase = true)) {
                val base = displayName.substringAfterLast('/').lowercase()
                require(base in allowed) { "不支持的 TSV 文件名：$base（应为 user*.tsv）" }
                context.contentResolver.openInputStream(uri)?.use { input ->
                    File(stage, base).outputStream().use { output -> input.copyTo(output) }
                } ?: error("无法读取所选文件")
            } else {
                var totalBytes = 0L
                val maxBytes = 64L * 1024 * 1024
                context.contentResolver.openInputStream(uri)?.use { raw ->
                    ZipInputStream(raw).use { zis ->
                        var entry: ZipEntry? = zis.nextEntry
                        var count = 0
                        while (entry != null) {
                            count++
                            require(count <= 32) { "压缩包条目过多，不是有效的学习词库备份" }
                            if (!entry.isDirectory) {
                                val name = entry.name.substringAfterLast('/')
                                require(!entry.name.contains("..")) { "压缩包包含非法路径：${entry.name}" }
                                if (name in allowed) {
                                    val out = File(stage, name)
                                    out.outputStream().use { fos ->
                                        val buf = ByteArray(8192)
                                        while (true) {
                                            val n = zis.read(buf)
                                            if (n <= 0) break
                                            totalBytes += n
                                            require(totalBytes <= maxBytes) { "解压后体积超过 64 MB 限制" }
                                            fos.write(buf, 0, n)
                                        }
                                    }
                                }
                            }
                            zis.closeEntry()
                            entry = zis.nextEntry
                        }
                    }
                } ?: error("无法读取所选压缩包")
            }
            val raw = SettingsBridge.nativeImportLearnDir(imePath, stage.absolutePath, replace)
            json.decodeFromString(LearnTransferSummaryDto.serializer(), raw)
        } finally {
            stage.deleteRecursively()
        }
    }

    /** Exports learned tables as a Meridian-compatible `.zip` (`manifest.json` + `user*.tsv`). */
    suspend fun exportLearnZipToUri(uri: Uri): LearnTransferSummaryDto = withContext(Dispatchers.IO) {
        val stage = File(context.cacheDir, "learn-export-${System.nanoTime()}").apply { mkdirs() }
        try {
            val raw = SettingsBridge.nativeExportLearnDir(imePath, stage.absolutePath)
            val summary = json.decodeFromString(LearnTransferSummaryDto.serializer(), raw)
            context.contentResolver.openOutputStream(uri)?.use { out ->
                ZipOutputStream(out).use { zos ->
                    val files = stage.listFiles()?.sortedBy { it.name }.orEmpty()
                    for (f in files) {
                        if (!f.isFile) continue
                        zos.putNextEntry(ZipEntry(f.name))
                        f.inputStream().use { it.copyTo(zos) }
                        zos.closeEntry()
                    }
                }
            } ?: error("无法写入目标文件")
            summary
        } finally {
            stage.deleteRecursively()
        }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return c.getString(idx)
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }
}
