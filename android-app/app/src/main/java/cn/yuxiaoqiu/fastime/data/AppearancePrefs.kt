package cn.yuxiaoqiu.fastime.data

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
enum class ThemeMode { SYSTEM, LIGHT, DARK }

@Serializable
enum class KeyboardPalette { YUERCHU, DYNAMIC }

@Serializable
data class AppearancePrefs(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val keyboardPalette: KeyboardPalette = KeyboardPalette.YUERCHU,
    val reducedMotion: Boolean = false,
)

object AppearanceStore {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private fun file(imeDir: File): File = File(imeDir, "appearance.json")

    fun load(imeDir: File): AppearancePrefs {
        val f = file(imeDir)
        if (!f.isFile) return AppearancePrefs()
        return runCatching { json.decodeFromString(AppearancePrefs.serializer(), f.readText()) }
            .getOrElse { AppearancePrefs() }
    }

    fun save(imeDir: File, prefs: AppearancePrefs) {
        imeDir.mkdirs()
        val f = file(imeDir)
        val tmp = File(imeDir, "appearance.json.tmp")
        tmp.writeText(json.encodeToString(prefs))
        tmp.renameTo(f)
    }
}
