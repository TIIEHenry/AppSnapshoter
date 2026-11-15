package tiiehenry.android.app.snapshot.main.apps
// 验收：AS-75.1。

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.app.snapshot.app.AppFilterType
import tiiehenry.android.app.snapshot.app.AppInfo
import tiiehenry.android.app.snapshot.main.launch.batch.BatchTestStubAppManager
import tiiehenry.android.app.snapshot.main.launch.batch.BatchTestStubFileSystem

/** 忽略键对齐已安装目录后的行和空态。 */
class IgnoredAppsPageTest {

    private val bothTypes = setOf(AppFilterType.SYSTEM, AppFilterType.USER)

    @Test fun `installed and missing keys both get a row`() {
        val installed = app("a")
        val page = ignoredAppsPage(
            ignoredKeys = listOf("a@0", "b@0", "a@10"),
            catalogLoaded = true,
            installed = listOf(installed),
            query = "",
            filterTypes = bothTypes,
        )
        val rows = page!!.rows
        val shown = rows.filterIsInstance<IgnoredAppRow.Installed>()
        val missing = rows.filterIsInstance<IgnoredAppRow.Missing>()
        assertEquals(1, shown.size)
        assertSame(installed, shown.single().app)
        assertEquals(setOf("b" to 0, "a" to 10), missing.map { it.packageName to it.userId }.toSet())
        assertFalse(page.noIgnoredKeys)
    }

    @Test fun `unloaded catalog does not invent missing rows`() {
        val installed = app("a")
        val page = ignoredAppsPage(
            ignoredKeys = listOf("a@0", "b@0", "a@10"),
            catalogLoaded = false,
            installed = listOf(installed),
            query = "",
            filterTypes = bothTypes,
        )!!
        assertEquals(1, page.rows.size)
        assertTrue(page.rows.single() is IgnoredAppRow.Installed)
        assertFalse(page.noIgnoredKeys)

        val waiting = ignoredAppsPage(
            ignoredKeys = listOf("b@0"),
            catalogLoaded = false,
            installed = emptyList(),
            query = "",
            filterTypes = bothTypes,
        )!!
        assertTrue(waiting.rows.isEmpty())
        assertFalse(waiting.noIgnoredKeys)
    }

    @Test fun `empty keys are the empty state`() {
        val page = ignoredAppsPage(
            ignoredKeys = emptyList(),
            catalogLoaded = false,
            installed = emptyList(),
            query = "",
            filterTypes = bothTypes,
        )!!
        assertTrue(page.noIgnoredKeys)
        assertTrue(page.rows.isEmpty())
    }

    @Test fun `a search that hides every row is not the empty state`() {
        val installed = app("a").also { it.presetLabel("Alpha") }
        val page = ignoredAppsPage(
            ignoredKeys = listOf("a@0", "b@0"),
            catalogLoaded = true,
            installed = listOf(installed),
            query = "zzz",
            filterTypes = bothTypes,
        )!!
        assertTrue(page.rows.isEmpty())
        assertFalse(page.noIgnoredKeys)
    }

    @Test fun `system chip hides installed user apps and still lists missing keys`() {
        val userApp = app("user.pkg").also { it.presetLabel("User") }
        val systemApp = app("sys.pkg").also {
            it.isSystemApp = true
            it.presetLabel("System")
        }
        val page = ignoredAppsPage(
            ignoredKeys = listOf("user.pkg@0", "sys.pkg@0", "gone.pkg@10"),
            catalogLoaded = true,
            installed = listOf(userApp, systemApp),
            query = "",
            filterTypes = setOf(AppFilterType.SYSTEM),
        )!!
        val shown = page.rows.filterIsInstance<IgnoredAppRow.Installed>()
        val missing = page.rows.filterIsInstance<IgnoredAppRow.Missing>()
        assertEquals(listOf(systemApp), shown.map { it.app })
        assertEquals(listOf("gone.pkg" to 10), missing.map { it.packageName to it.userId })
        assertFalse(page.noIgnoredKeys)
    }

    @Test fun `a failed read is not an empty page`() {
        assertNull(
            ignoredAppsPage(
                ignoredKeys = null,
                catalogLoaded = true,
                installed = emptyList(),
                query = "",
                filterTypes = bothTypes,
            )
        )
    }

    private fun app(packageName: String): AppInfo =
        AppInfo(BatchTestStubFileSystem, BatchTestStubAppManager, packageName, 0)
}
