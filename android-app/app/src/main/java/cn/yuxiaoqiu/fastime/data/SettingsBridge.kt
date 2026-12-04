package cn.yuxiaoqiu.fastime.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * JNI bridge for FastIME's standalone Settings UI (`fastime/android/src/settings_jni.rs`).
 * All operations execute natively in Rust over `fastime-config`, `fastime-dict` and `fastime-engine`.
 */
internal object SettingsBridge {
    init {
        System.loadLibrary("fastime")
    }

    @JvmStatic external fun nativeLoadConfig(dataDir: String): String
    @JvmStatic external fun nativeSaveConfig(dataDir: String, configJson: String): String
    @JvmStatic external fun nativeListDicts(dataDir: String): String
    @JvmStatic external fun nativeImportMdict(dataDir: String, srcPath: String): String
    @JvmStatic external fun nativeImportRime(dataDir: String, srcPath: String, license: String?): String
    @JvmStatic external fun nativeSetDictEnabled(dataDir: String, file: String, enabled: Boolean): Boolean
    @JvmStatic external fun nativeMoveDict(dataDir: String, file: String, delta: Int): Boolean
    @JvmStatic external fun nativeRemoveDict(dataDir: String, file: String): Boolean
    @JvmStatic external fun nativeListLearned(dataDir: String, query: String?, limit: Int): String
    @JvmStatic external fun nativeForgetWord(dataDir: String, text: String)
    @JvmStatic external fun nativeForgetAll(dataDir: String)
    @JvmStatic external fun nativeHintsStatus(dataDir: String): String
    @JvmStatic external fun nativeClearHints(dataDir: String)
    @JvmStatic external fun nativeExportLearnDir(dataDir: String, outDir: String): String
    @JvmStatic external fun nativeImportLearnDir(dataDir: String, srcDir: String, replace: Boolean): String
}

@Serializable
data class HostConfigDto(
    val version: Int = 1,
    val scheme: String = "grid",
    @SerialName("page_size") val pageSize: Int = 5,
    val punctuation: String = "full_width",
    val learning: Boolean = true,
    @SerialName("private_apps") val privateApps: List<String> = emptyList(),
    @SerialName("debug_log") val debugLog: Boolean = false,
    @SerialName("context_apps") val contextApps: List<String> = emptyList(),
    val prediction: Boolean = true,
    @SerialName("haptic_feedback") val hapticFeedback: Boolean = true,
    @SerialName("key_preview") val keyPreview: Boolean = true,
    @SerialName("keyboard_height_percent") val keyboardHeightPercent: Int = 100,
    @SerialName("long_press_ms") val longPressMs: Int = 300,
)

@Serializable
data class DictInfoDto(
    val file: String,
    val id: String = "",
    val name: String,
    val description: String = "",
    val authors: List<String> = emptyList(),
    val license: String = "UNKNOWN",
    val languages: List<String> = emptyList(),
    val kind: String = "chinese",
    val schemes: List<String> = emptyList(),
    val toned: Boolean = false,
    val version: String = "",
    val entries: Long = 0,
    @SerialName("size_bytes") val sizeBytes: Long = 0,
    val enabled: Boolean = true,
    val priority: Int = 0,
    val state: String = "ready",
)

@Serializable
data class ImportSummaryDto(
    val file: String,
    val name: String,
    val entries: Long,
    val toned: Boolean,
    val license: String,
    val upgraded: Boolean,
)

@Serializable
data class LearnedItemDto(
    val text: String,
    val code: String? = null,
    val count: Int = 0,
    @SerialName("is_user_word") val isUserWord: Boolean = false,
)

@Serializable
data class LearnedSummaryDto(
    @SerialName("total_words") val totalWords: Int = 0,
    @SerialName("total_weights") val totalWeights: Int = 0,
    val items: List<LearnedItemDto> = emptyList(),
)

@Serializable
data class HintsStatusDto(
    val count: Int = 0,
    val sample: List<String> = emptyList(),
)

@Serializable
data class LearnTransferSummaryDto(
    val words: Int = 0,
    val weights: Int = 0,
    val choices: Int = 0,
)
