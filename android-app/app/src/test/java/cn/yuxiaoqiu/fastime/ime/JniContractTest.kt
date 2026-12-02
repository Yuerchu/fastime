package cn.yuxiaoqiu.fastime.ime

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Verifies every `external fun` declared in both `EngineBridge` and
 * `SettingsBridge` has a matching `Java_cn_yuxiaoqiu_fastime_*` symbol in
 * `fastime/android/src/{jni,settings_jni}.rs` (and vice versa).
 */
class JniContractTest {
    private fun repoRoot(): File {
        var dir = File(System.getProperty("user.dir") ?: ".")
        repeat(6) {
            if (File(dir, "android/src/jni.rs").isFile) return dir
            dir = dir.parentFile ?: return dir
        }
        error("could not locate fastime repository root from ${System.getProperty("user.dir")}")
    }

    @Test
    fun engineBridgeMatchesRustExports() {
        val root = repoRoot()
        val rust = File(root, "android/src/jni.rs").readText()
        val exported = Regex("""Java_cn_yuxiaoqiu_fastime_ime_EngineBridge_(native\w+)""")
            .findAll(rust).map { it.groupValues[1] }.toSortedSet()
        val kotlin = File(root, "android-app/app/src/main/java/cn/yuxiaoqiu/fastime/ime/Engine.kt").readText()
        val declared = Regex("""external fun (native\w+)""").findAll(kotlin).map { it.groupValues[1] }.toSortedSet()
        assertEquals(declared, exported)
    }

    @Test
    fun settingsBridgeMatchesRustExports() {
        val root = repoRoot()
        val rust = File(root, "android/src/settings_jni.rs").readText()
        val exported = Regex("""Java_cn_yuxiaoqiu_fastime_data_SettingsBridge_(native\w+)""")
            .findAll(rust).map { it.groupValues[1] }.toSortedSet()
        val kotlin = File(root, "android-app/app/src/main/java/cn/yuxiaoqiu/fastime/data/SettingsBridge.kt").readText()
        val declared = Regex("""external fun (native\w+)""").findAll(kotlin).map { it.groupValues[1] }.toSortedSet()
        assertEquals(declared, exported)
    }
}
