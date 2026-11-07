package tiiehenry.android.app.snapshot.main.launch

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 这些约束落在 View 回调里，单测没有 Android 运行时，只能扫源码。验收：AS-22.1（两个配置管理器的用例）。 */
class LaunchUiSourceGuardTest {

    @Test
    fun `sort mode confirm button exits sort mode`() {
        val text = source("main/launch/GroupsAdapter.kt")
        val listener = Regex("""btnConfirm\.setOnClickListener\s*\{\s*exitSortModeIfActive\(\)\s*}""")
        assertTrue("btnConfirm must call exitSortModeIfActive()", listener.containsMatchIn(text))
    }

    @Test
    fun `shot options listeners do not write the shared shot config`() {
        val text = source("main/launch/config/ShotOptionsManager.kt")
        assertFalse(Regex("""shotConfig\.\w+\s*=""").containsMatchIn(text))
    }

    @Test
    fun `action config is written only in saveToActionConfig`() {
        val text = source("main/launch/config/ActionConfigManager.kt")
        val outsideSave = text.replace(
            Regex("""fun saveToActionConfig\(config: ActionConfig\)\s*\{[^}]*}"""),
            "",
        )
        assertFalse(Regex("""actionConfig\.\w+\s*=""").containsMatchIn(outsideSave))
        assertFalse(Regex("""actionConfig\.set\w+\(""").containsMatchIn(outsideSave))
    }

    private fun source(relativeToPackage: String): String {
        val relative = "src/main/java/tiiehenry/android/app/snapshot/$relativeToPackage"
        var dir = File(System.getProperty("user.dir")).absoluteFile
        repeat(8) {
            val moduleFile = File(dir, relative)
            if (moduleFile.isFile) return moduleFile.readText()
            val repoFile = File(dir, "app/$relative")
            if (repoFile.isFile) return repoFile.readText()
            dir = dir.parentFile ?: return@repeat
        }
        error("$relativeToPackage not found from ${File(System.getProperty("user.dir")).absolutePath}")
    }
}
