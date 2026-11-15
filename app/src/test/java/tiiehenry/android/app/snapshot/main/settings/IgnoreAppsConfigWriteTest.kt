package tiiehenry.android.app.snapshot.main.settings
// 验收：AS-74.1。

import com.alibaba.fastjson2.JSON
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tiiehenry.android.app.snapshot.app.AppInfo
import tiiehenry.android.app.snapshot.config.ConfigFileStore
import tiiehenry.android.app.snapshot.main.launch.batch.BatchTestStubAppManager
import tiiehenry.android.app.snapshot.main.launch.batch.BatchTestStubFileSystem
import java.io.File
import java.io.IOException

/** 忽略列表经 ConfigFileStore 写入；读失败才能重置，写失败不改缓存。 */
class IgnoreAppsConfigWriteTest {

    @get:Rule val temp = TemporaryFolder()
    private lateinit var file: File

    @Before fun setUp() {
        ConfigFileStore.resetHooks()
        file = File(temp.root, "ignored_apps.json")
        IgnoreAppsConfig.ignoredAppsFileOverride = file
        IgnoreAppsConfig.ignoredAppsTextReader = null
        IgnoreAppsConfig.clearCache()
    }

    @After fun tearDown() {
        ConfigFileStore.resetHooks()
        IgnoreAppsConfig.ignoredAppsFileOverride = null
        IgnoreAppsConfig.ignoredAppsTextReader = null
        IgnoreAppsConfig.clearCache()
    }

    @Test fun `save replaces through ConfigFileStore`() {
        file.writeText("""["com.a@0"]""")
        assertEquals(setOf("com.a@0"), IgnoreAppsConfig.ignoredKeySetOrNull())
        var replaced = false
        val original = ConfigFileStore.replaceTemp
        ConfigFileStore.replaceTemp = { tempFile, target ->
            replaced = true
            original(tempFile, target)
        }
        IgnoreAppsConfig.removeIgnoredApp("com.a", 0)
        assertTrue(replaced)
        assertEquals(emptySet<String>(), IgnoreAppsConfig.ignoredKeySetOrNull())
        assertEquals(emptyList<String>(), JSON.parseArray(file.readText(), String::class.java)?.toList())
        assertNoTempFiles()
    }

    @Test fun `failed temp write keeps the file bytes and the cached keys`() {
        file.writeText("""["com.a@0"]""")
        assertEquals(setOf("com.a@0"), IgnoreAppsConfig.ignoredKeySetOrNull())
        val before = file.readBytes()
        ConfigFileStore.afterTempOpened = { throw IOException("full") }
        IgnoreAppsConfig.removeIgnoredApp("com.a", 0)
        assertArrayEquals(before, file.readBytes())
        assertEquals(setOf("com.a@0"), IgnoreAppsConfig.ignoredKeySetOrNull())
        assertNoTempFiles()
    }

    @Test fun `failed replace keeps the file bytes and the cached keys`() {
        file.writeText("""["com.a@0"]""")
        assertEquals(setOf("com.a@0"), IgnoreAppsConfig.ignoredKeySetOrNull())
        val before = file.readBytes()
        ConfigFileStore.replaceTemp = { _, _ -> throw IOException("replace") }
        IgnoreAppsConfig.saveIgnoredAppKeys(listOf("com.b@0"))
        assertArrayEquals(before, file.readBytes())
        assertEquals(setOf("com.a@0"), IgnoreAppsConfig.ignoredKeySetOrNull())
        assertNoTempFiles()
    }

    @Test fun `empty or truncated file stays null and is not rewritten`() {
        val app = AppInfo(BatchTestStubFileSystem, BatchTestStubAppManager, "com.a", 0)
        for (content in listOf("", """["com.a@0""")) {
            file.writeText(content)
            IgnoreAppsConfig.clearCache()
            val before = file.readBytes()
            assertNull(IgnoreAppsConfig.ignoredKeySetOrNull())
            IgnoreAppsConfig.removeIgnoredApp("com.a", 0)
            IgnoreAppsConfig.addIgnoredApp(app)
            assertArrayEquals(before, file.readBytes())
            assertNull(IgnoreAppsConfig.ignoredKeySetOrNull())
        }
    }

    @Test fun `reset keeps the damaged bytes under a backup name and then accepts a new key`() {
        val damaged = """["com.a@0"""
        file.writeText(damaged)
        assertNull(IgnoreAppsConfig.ignoredKeySetOrNull())
        assertTrue(IgnoreAppsConfig.resetFailedIgnoredApps(1_700_000_000_000L))
        val backup = File(temp.root, "ignored_apps.json.1700000000000.bak")
        assertEquals(damaged, backup.readText())
        assertFalse(file.exists())
        assertEquals(emptySet<String>(), IgnoreAppsConfig.ignoredKeySetOrNull())
        IgnoreAppsConfig.addIgnoredApp(
            AppInfo(BatchTestStubFileSystem, BatchTestStubAppManager, "com.new", 0),
        )
        assertEquals(setOf("com.new@0"), IgnoreAppsConfig.ignoredKeySetOrNull())
        assertEquals(listOf("com.new@0"), JSON.parseArray(file.readText(), String::class.java)?.toList())
    }

    @Test fun `reset does nothing unless the read failed`() {
        file.writeText("""["com.a@0"]""")
        val before = file.readBytes()
        assertFalse(IgnoreAppsConfig.resetFailedIgnoredApps(5L))
        assertArrayEquals(before, file.readBytes())
        assertEquals(setOf("com.a@0"), IgnoreAppsConfig.ignoredKeySetOrNull())
        assertFalse(IgnoreAppsConfig.resetFailedIgnoredApps(6L))
        assertArrayEquals(before, file.readBytes())
        assertTrue(temp.root.list().orEmpty().none { it.endsWith(".bak") })
    }

    @Test fun `reset does not replace an existing backup`() {
        file.writeText("")
        File(temp.root, "ignored_apps.json.7.bak").writeText("keep")
        assertNull(IgnoreAppsConfig.ignoredKeySetOrNull())
        assertFalse(IgnoreAppsConfig.resetFailedIgnoredApps(7L))
        assertEquals("", file.readText())
        assertEquals("keep", File(temp.root, "ignored_apps.json.7.bak").readText())
        assertNull(IgnoreAppsConfig.ignoredKeySetOrNull())
    }

    private fun assertNoTempFiles() {
        val temps = temp.root.list().orEmpty().filter { it.contains(".tmp") || it.startsWith(".") }
        assertEquals(emptyList<String>(), temps)
    }
}
