package tiiehenry.android.app.snapshot.main.launch
// 验收：AS-18.6、AS-18.7、AS-36.3。

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 这些约束落在 View 回调里，单测没有 Android 运行时，只能扫源码。验收：AS-22.1（两个配置管理器的用例）、AS-18、AS-36。 */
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

    @Test
    fun `group config dialog reads and saves the repository instance`() {
        val text = source("main/launch/group/GroupConfigFragment.kt")
        assertFalse(Regex("""GroupConfig\(""").containsMatchIn(text))
        assertFalse(text.contains("fragment.groupConfig"))
        assertFalse(text.contains("onConfigSavedListener"))
        assertTrue(Regex("""resolveGroup\(""").findAll(text).count() >= 2)
        assertTrue(text.contains("setFragmentResult("))
        assertTrue(text.substringAfter("fun saveConfig").contains("resolveGroup("))
        assertTrue(text.substringAfter("fun saveConfig").contains("saveContents("))
    }

    @Test
    fun `config dialogs save copies and keep the sheet open when the write is refused`() {
        for (path in listOf(
            "main/launch/group/GroupConfigFragment.kt",
            "main/launch/app/AppConfigFragment.kt",
        )) {
            val text = source(path)
            assertTrue(text.contains("saveContents("))
            assertTrue(text.contains("reloadIfChanged()"))
            val listener = text.substringAfter("btnSave.setOnClickListener")
            assertTrue(listener.contains("catch (_: ConfigReadFailedException)"))
            assertTrue(listener.contains("catch (_: IOException)"))
            val readCatch = listener.substringAfter("catch (_: ConfigReadFailedException)")
                .substringBefore("catch")
            val ioCatch = listener.substringAfter("catch (_: IOException)")
                .substringBefore("private fun")
            assertFalse(readCatch.contains("dismiss()"))
            assertFalse(ioCatch.contains("dismiss()"))
            assertFalse(Regex("""\.shotConfig\.\w+\s*=""").containsMatchIn(text))
            assertFalse(Regex("""\.excludeConfig\.\w+\s*=""").containsMatchIn(text))
            assertFalse(Regex("""\.actionConfig\.\w+\s*=""").containsMatchIn(text))
            assertFalse(Regex("""\.action\.\w+\s*=""").containsMatchIn(text))
        }
        val extra = source("main/launch/config/ExtraItemsManager.kt")
        assertFalse(extra.contains("saveExtraItems"))
        assertTrue(extra.contains("fun saveToConfig(): List<ExtraCompressItem>"))
    }

    @Test
    fun `config dialogs load compression algorithms off the main thread`() {
        for (path in listOf(
            "main/launch/group/GroupConfigFragment.kt",
            "main/launch/app/AppConfigFragment.kt",
        )) {
            val text = source(path)
            assertFalse(text.contains("val fileSystem"))
            assertFalse(text.contains("get() = SnapshotApp.getInstance().fileSystem"))
            val calls = Regex("""supportedAlgorithms\(\)""").findAll(text).toList()
            assertEquals(1, calls.size)
            val algo = calls.single().range.first
            val io = text.lastIndexOf("Dispatchers.IO", algo)
            assertTrue("$path should load algorithms on IO", io >= 0)
        }
    }

    /** 验收：AS-18。绑定自定义排序只排序，不写盘。 */
    @Test
    fun `binding a custom sort card does not write the group config`() {
        val body = functionBody(source("main/launch/GroupsAdapter.kt"), "private fun applySorting(")
        for (call in listOf("save(", "saveGroupData(", "saveSortConfig(", "updateGroupData(")) {
            assertFalse(call, body.contains(call))
        }
    }

    /** 验收：AS-18。拖拽、排序方式和锁定的写入都在 try 里。尾随 lambda 写成 `name {`。 */
    @Test
    fun `archive page config writes sit inside try`() {
        val names = listOf("updateGroupData", "saveGroupData", "addToLockedList", "removeFromLockedList")
        for (path in listOf(
            "main/launch/GroupsAdapter.kt",
            "main/launch/GroupActionsController.kt",
            "main/launch/popup/ArchiveItemPopupMenu.kt",
        )) {
            val text = source(path)
            val writes = names.flatMap { callSites(text, it) }
            assertTrue(path, writes.isNotEmpty())
            for (at in writes) {
                assertTrue("$path:$at", callInsideTry(text, at))
            }
        }
    }

    /** 验收：r11-4。不可达用户的信息按钮不启用。 */
    @Test
    fun `archive info button stays disabled when the user is unreachable`() {
        val text = source("main/launch/popup/ArchiveItemPopupMenu.kt")
        assertTrue(text.contains("btnInfo.isEnabled = isAppInstalled && detailsReachable"))
        assertTrue(text.contains("resolveAppDetailsRoute("))
        assertTrue(text.contains("AppDetailsRoute.Unreachable"))
    }

    @Test
    fun `group set header ignores tune and long press while a batch is running`() {
        val text = source("main/launch/groupset/GroupSetHeaderBinder.kt")
        val longPress = text.substringAfter("setOnLongClickListener")
        val tune = longPress.substringAfter("btnTune.setOnClickListener")
        assertTrue(longPress.substringBefore("GroupSetSettingFragment").contains("isBatchRunning"))
        assertTrue(tune.substringBefore("GroupSetSettingFragment").contains("isBatchRunning"))
    }

    private fun functionBody(text: String, signature: String): String {
        val at = text.indexOf(signature)
        check(at >= 0) { signature }
        val open = text.indexOf('{', at)
        return text.substring(open, matchingBrace(text, open) + 1)
    }

    private fun callSites(text: String, name: String): List<Int> {
        val sites = mutableListOf<Int>()
        var from = 0
        while (true) {
            val at = text.indexOf(name, from)
            if (at < 0) break
            val prev = if (at == 0) ' ' else text[at - 1]
            val after = text.substring(at + name.length).dropWhile { it.isWhitespace() }
            if (!prev.isLetterOrDigit() && (after.startsWith("(") || after.startsWith("{"))) {
                sites += at
            }
            from = at + name.length
        }
        return sites
    }

    /** 从调用点往回找包住它的 `{`，括号配平后前一个词是 try。 */
    private fun callInsideTry(text: String, at: Int): Boolean {
        var depth = 0
        var i = at
        while (i > 0) {
            i--
            when (text[i]) {
                '}' -> depth++
                '{' -> {
                    if (depth == 0) {
                        val before = text.substring(0, i).trimEnd()
                        val boundary = before.length - 4
                        if (before.endsWith("try") && (boundary < 0 || !before[boundary].isLetterOrDigit())) {
                            return true
                        }
                    } else {
                        depth--
                    }
                }
            }
        }
        return false
    }

    private fun matchingBrace(text: String, open: Int): Int {
        var depth = 0
        for (i in open until text.length) {
            when (text[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        error("unbalanced brace at $open")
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
