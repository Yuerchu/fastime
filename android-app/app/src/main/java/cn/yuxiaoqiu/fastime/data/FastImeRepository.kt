package cn.yuxiaoqiu.fastime.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import java.io.File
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
