package tiiehenry.android.app.snapshot.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 验收：AS-34.4。界面层（`main/`、`ui/`）不直接向 Root 服务查安装状态、名称、图标或运行状态；
 * 只读 `ArchivedApp.runtime` 与 `AppInfo.label`，刷新必须写在 `withContext(Dispatchers.IO)` 里。
 */
class UiRootQueriesSourceTest {

    private val forbidden = listOf(
        Regex("""\.isInstalled\("""),
        Regex("""\.isPackageRunning\("""),
        Regex("""\.loadLabel\("""),
        Regex("""\.loadIcon\("""),
        Regex("""\.refreshLabel\("""),
        Regex("""appInfo\.appManager\b"""),
        Regex("""AppStatusHelper\.installState\("""),
    )

    private val refresh = Regex("""\brefreshRuntimes?\(""")

    @Test fun `UI sources do not query the Root service for app state directly`() {
        val files = uiSources()
        assertTrue(files.size > 20)
        val offenders = files.flatMap { file ->
            file.readLines().mapIndexedNotNull { index, line ->
                "${file.name}:${index + 1}: ${line.trim()}".takeIf { forbidden.any { it.containsMatchIn(line) } }
            }
        }
        assertEquals(emptyList<String>(), offenders)
    }

    @Test fun `UI refreshes app state only inside an IO context`() {
        val offenders = uiSources().flatMap { file ->
            file.readLines().mapIndexedNotNull { index, line ->
                "${file.name}:${index + 1}: ${line.trim()}".takeIf {
                    refresh.containsMatchIn(line) && "withContext(Dispatchers.IO)" !in line &&
                        !line.trimStart().startsWith("fun ") && !line.trimStart().startsWith("/")
                }
            }
        }
        assertEquals(emptyList<String>(), offenders)
    }

    @Test fun `ArchivedApp exposes no property that calls the Root service on read`() {
        val text = packageSource("group/ArchivedApp.kt")
        assertTrue("val isRunning" !in text)
        val info = packageSource("app/AppInfo.kt")
        assertTrue("val icon" !in info)
        assertTrue(Regex("""val label: String\s+get\(\) = resolvedLabel \?: archiveLabel \?: packageName""").containsMatchIn(info))
    }

    private fun uiSources(): List<File> = listOf("main", "ui").flatMap { dir ->
        packageDir(dir).walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    }

    private fun packageSource(relative: String): String = File(packageDir("."), relative).readText()

    private fun packageDir(relativeToPackage: String): File {
        val relative = "src/main/java/tiiehenry/android/app/snapshot/$relativeToPackage"
        var dir = File(System.getProperty("user.dir")).absoluteFile
        repeat(8) {
            val moduleDir = File(dir, relative)
            if (moduleDir.isDirectory) return moduleDir
            val repoDir = File(dir, "app/$relative")
            if (repoDir.isDirectory) return repoDir
            dir = dir.parentFile ?: return@repeat
        }
        error("source directory not found: $relative")
    }
}
