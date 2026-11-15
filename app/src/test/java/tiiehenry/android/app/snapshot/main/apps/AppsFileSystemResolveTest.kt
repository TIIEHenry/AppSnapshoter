package tiiehenry.android.app.snapshot.main.apps
// 验收：AS-76.1。

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import tiiehenry.android.app.snapshot.app.AppInfo
import tiiehenry.android.app.snapshot.app.tag.AppTag
import tiiehenry.android.app.snapshot.app.tag.AppTagHelper
import tiiehenry.android.app.snapshot.group.ScriptedFileSystem
import tiiehenry.android.app.snapshot.group.SnapGroup
import tiiehenry.android.app.snapshot.group.detach
import tiiehenry.android.app.snapshot.main.launch.batch.BatchTestStubAppManager
import tiiehenry.android.app.snapshot.main.launch.batch.BatchTestStubFileSystem
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.fs.IFileType

/** 已有 fileSystem 不被失败解析覆盖；为空且选了分组标签时才解析。 */
class AppsFileSystemResolveTest {

    @Before fun setUp() {
        AppTagHelper.clearCache()
    }

    @After fun tearDown() {
        AppTagHelper.resetProviders()
        AppTagHelper.clearCache()
    }

    @Test fun `existing file system is kept when resolve throws`() {
        val original = ScriptedFileSystem().apply {
            onFileType = { IFileType.TYPE_DIR }
        }
        val app = app("com.example")
        val group = SnapGroup("g").detach(path = "/snap/g", userId = 0)
        val (fs, rows) = filterAppsWithFileSystem(
            apps = listOf(app),
            tagIds = setOf("group_g"),
            groups = listOf(group),
            current = original,
            resolve = { throw IllegalStateException("down") },
        )
        assertSame(original, fs)
        assertEquals(listOf(app), rows)
    }

    @Test fun `null file system resolves on the second filter after a failure`() {
        val app = app("com.example")
        val group = SnapGroup("g").detach(path = "/snap/g", userId = 0)
        val scripted = ScriptedFileSystem().apply {
            onFileType = { path ->
                if (path == "/snap/g/com.example") IFileType.TYPE_DIR else IFileType.TYPE_NONE
            }
        }
        var calls = 0
        val resolve: () -> IFileSystem = {
            calls += 1
            if (calls == 1) throw IllegalStateException("down")
            scripted
        }
        val (firstFs, firstRows) = filterAppsWithFileSystem(
            apps = listOf(app),
            tagIds = setOf("group_g"),
            groups = listOf(group),
            current = null,
            resolve = resolve,
        )
        assertNull(firstFs)
        assertTrue(firstRows.isEmpty())
        val (secondFs, secondRows) = filterAppsWithFileSystem(
            apps = listOf(app),
            tagIds = setOf("group_g"),
            groups = listOf(group),
            current = firstFs,
            resolve = resolve,
        )
        assertSame(scripted, secondFs)
        assertEquals(listOf(app), secondRows)
        assertEquals(2, calls)
    }

    @Test fun `missing file system without a group tag does not resolve`() {
        val app = app("com.example")
        var calls = 0
        val resolve: () -> IFileSystem = {
            calls += 1
            throw IllegalStateException("no")
        }
        val (fs, rows) = filterAppsWithFileSystem(
            apps = listOf(app),
            tagIds = emptySet(),
            groups = emptyList(),
            current = null,
            resolve = resolve,
        )
        assertEquals(0, calls)
        assertNull(fs)
        assertEquals(listOf(app), rows)
        val (xposedFs, _) = filterAppsWithFileSystem(
            apps = listOf(app),
            tagIds = setOf(AppTag.TAG_XPOSED),
            groups = emptyList(),
            current = null,
            resolve = resolve,
        )
        assertEquals(0, calls)
        assertNull(xposedFs)
    }

    @Test fun `stale generation does not store a resolved file system`() {
        val resolved = ScriptedFileSystem()
        val existing = ScriptedFileSystem()
        assertNull(
            storeFileSystemIfCurrent(
                current = null,
                resolved = resolved,
                generation = 1,
                currentGeneration = 2,
            )
        )
        assertSame(
            resolved,
            storeFileSystemIfCurrent(
                current = null,
                resolved = resolved,
                generation = 2,
                currentGeneration = 2,
            )
        )
        assertSame(
            existing,
            storeFileSystemIfCurrent(
                current = existing,
                resolved = resolved,
                generation = 1,
                currentGeneration = 2,
            )
        )
        assertNull(
            storeFileSystemIfCurrent(
                current = null,
                resolved = null,
                generation = 1,
                currentGeneration = 1,
            )
        )
    }

    private fun app(packageName: String): AppInfo =
        AppInfo(BatchTestStubFileSystem, BatchTestStubAppManager, packageName, 0).also {
            it.forceXposedModule = false
        }
}
