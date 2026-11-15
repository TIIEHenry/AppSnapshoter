package tiiehenry.android.app.snapshot.group
// 验收：AS-09.5。

import android.content.pm.PackageInfo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.app.snapshot.app.AppInfo
import tiiehenry.android.app.snapshot.archive.MetaInfoHelper
import tiiehenry.android.app.snapshot.main.launch.batch.BatchTestStubAppManager
import tiiehenry.android.app.snapshot.main.launch.batch.BatchTestStubFileSystem
import tiiehenry.android.snapshot.app.IAppManager
import tiiehenry.android.snapshot.fs.IFileType
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** 验收：AS-08.1。 */
class SnapGroupLoadTest {

    @Test(timeout = 8000)
    fun concurrentReloadDropsPackagesFilledBeforeReplace() {
        val groupPath = "/snap/g"
        val group = SnapGroup("g").detach(groupPath)
        val stale = ArchivedApp(group, "$groupPath/com.old", "$groupPath/com.old.png")
        stale.archivesComplete = true
        group.replaceApps(listOf(stale))
        val intruder = ArchivedApp(group, "$groupPath/com.example", "$groupPath/com.example.png")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val groupLists = AtomicInteger()
        val fs = ScriptedFileSystem()
        fs.onListDir = { path ->
            if (path == groupPath) {
                if (groupLists.incrementAndGet() == 1) {
                    group.replaceApps(group.apps + intruder)
                    entered.countDown()
                    if (!release.await(3, TimeUnit.SECONDS)) {
                        throw IllegalStateException("reload listDir was not released")
                    }
                }
                mutableListOf("com.example")
            } else {
                mutableListOf()
            }
        }
        val reloadFailure = AtomicReference<Throwable>()
        val loadFailure = AtomicReference<Throwable>()
        val reloaded = AtomicReference<List<ArchivedApp>>()
        val loaded = AtomicReference<List<ArchivedApp>>()
        val loader = thread(start = true, isDaemon = true, name = "reload") {
            try {
                reloaded.set(group.loadApps(unusedContext, fs, BatchTestStubAppManager, true))
            } catch (t: Throwable) {
                reloadFailure.set(t)
            }
        }
        var follower: Thread? = null
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            follower = thread(start = true, isDaemon = true, name = "load") {
                try {
                    loaded.set(group.loadApps(unusedContext, fs, BatchTestStubAppManager, false))
                } catch (t: Throwable) {
                    loadFailure.set(t)
                }
            }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (System.nanoTime() < deadline &&
                follower.isAlive &&
                follower.state != Thread.State.BLOCKED
            ) {
                Thread.yield()
            }
            release.countDown()
            loader.join(3000)
            follower.join(3000)
            assertTrue(!loader.isAlive)
            assertTrue(!follower.isAlive)
        } finally {
            release.countDown()
            loader.join(3000)
            follower?.join(3000)
        }
        assertNull(reloadFailure.get()?.stackTraceToString(), reloadFailure.get())
        assertNull(loadFailure.get()?.stackTraceToString(), loadFailure.get())
        assertEquals(1, groupLists.get())
        assertEquals(listOf("com.example"), packageNames(group))
        assertSame(reloaded.get(), loaded.get())
        assertSame(group.apps.single(), reloaded.get()!!.single())
    }

    @Test
    fun listDirFailureLeavesOriginalAppsAndReloadFalseDoesNotReturnPartial() {
        val groupPath = "/snap/g"
        val group = SnapGroup("g").detach(groupPath)
        val kept = keptApp(group, "com.kept")
        var groupLists = 0
        val fs = ScriptedFileSystem()
        fs.onListDir = { path ->
            if (path == groupPath) {
                groupLists++
                throw IllegalStateException("listDir")
            }
            mutableListOf()
        }
        assertThrows(IllegalStateException::class.java) {
            group.loadApps(unusedContext, fs, BatchTestStubAppManager, true)
        }
        assertEquals(listOf(kept), group.apps.toList())
        assertSame(kept, group.apps.single())
        val listsAfterFailure = groupLists
        val again = group.loadApps(unusedContext, fs, BatchTestStubAppManager, false)
        assertSame(kept, again.single())
        assertEquals(listsAfterFailure, groupLists)
        assertEquals(listOf("com.kept"), packageNames(group))
    }

    @Test
    fun fileTypeFailureLeavesOriginalAppsAndReloadFalseDoesNotReturnPartial() {
        val groupPath = "/snap/g"
        val group = SnapGroup("g").detach(groupPath)
        val kept = keptApp(group, "com.kept")
        var groupLists = 0
        val fs = ScriptedFileSystem()
        fs.onListDir = { path ->
            if (path == groupPath) {
                groupLists++
                mutableListOf("com.fresh", "com.boom")
            } else {
                mutableListOf()
            }
        }
        fs.onFileType = { path ->
            if (path == childPath(groupPath, "com.boom")) {
                throw IllegalStateException("fileType")
            }
            IFileType.TYPE_DIR
        }
        assertThrows(IllegalStateException::class.java) {
            group.loadApps(unusedContext, fs, BatchTestStubAppManager, true)
        }
        assertEquals(1, group.apps.size)
        assertSame(kept, group.apps.single())
        val listsAfterFailure = groupLists
        val again = group.loadApps(unusedContext, fs, BatchTestStubAppManager, false)
        assertSame(kept, again.single())
        assertEquals(listsAfterFailure, groupLists)
        assertEquals(listOf("com.kept"), packageNames(group))
    }

    @Test
    fun fileTypeFailureOnEmptyGroupDoesNotCachePartialAsComplete() {
        val groupPath = "/snap/g"
        val group = SnapGroup("g").detach(groupPath)
        var groupLists = 0
        val fs = ScriptedFileSystem()
        fs.onListDir = { path ->
            if (path == groupPath) {
                groupLists++
                mutableListOf("com.fresh", "com.boom")
            } else {
                mutableListOf()
            }
        }
        fs.onFileType = { path ->
            if (path == childPath(groupPath, "com.boom")) {
                throw IllegalStateException("fileType")
            }
            IFileType.TYPE_DIR
        }
        assertThrows(IllegalStateException::class.java) {
            group.loadApps(unusedContext, fs, BatchTestStubAppManager, true)
        }
        assertTrue(group.apps.isEmpty())
        assertThrows(IllegalStateException::class.java) {
            group.loadApps(unusedContext, fs, BatchTestStubAppManager, false)
        }
        assertTrue(group.apps.isEmpty())
        assertEquals(2, groupLists)
    }

    /** 验收：AS-09。分组目录读不到时保留已发布成员，并记为扫描失败。 */
    @Test
    fun listDirNullKeepsPublishedAppsAndMarksScanFailed() {
        val group = SnapGroup("g").detach("/snap/g")
        keptApp(group, "com.kept")
        group.appsScanSucceeded = true
        val fs = ScriptedFileSystem()
        fs.onListDirOrNull = { null }
        val loaded = group.loadApps(unusedContext, fs, BatchTestStubAppManager, true)
        assertEquals(listOf("com.kept"), packageNames(group))
        assertEquals(listOf("com.kept"), packageNamesOf(loaded))
        assertFalse(group.appsScanSucceeded)
        assertFalse(group.isEmptyShell)
    }

    /** 验收：AS-09。空目录是一次成功扫描，成员表换成空表。 */
    @Test
    fun emptyDirectoryPublishesEmptyAppsAndMarksScanSucceeded() {
        val group = SnapGroup("g").detach("/snap/g")
        keptApp(group, "com.kept")
        val fs = ScriptedFileSystem()
        fs.onListDir = { mutableListOf() }
        group.loadApps(unusedContext, fs, BatchTestStubAppManager, true)
        assertTrue(group.apps.isEmpty())
        assertTrue(group.appsScanSucceeded)
        assertTrue(group.isEmptyShell)
    }

    /** 验收：AS-09。子项类型读不出时不替换已发布成员。 */
    @Test
    fun unreadableChildKeepsPublishedApps() {
        val groupPath = "/snap/g"
        val group = SnapGroup("g").detach(groupPath)
        keptApp(group, "com.kept")
        group.appsScanSucceeded = true
        val fs = ScriptedFileSystem()
        fs.onListDir = { mutableListOf("com.boom") }
        fs.onFileType = { IFileType.TYPE_OTHER }
        val loaded = group.loadApps(unusedContext, fs, BatchTestStubAppManager, true)
        assertEquals(listOf("com.kept"), packageNames(group))
        assertEquals(listOf("com.kept"), packageNamesOf(loaded))
        assertFalse(group.appsScanSucceeded)
        fs.onFileType = { IFileType.TYPE_NONE }
        group.appsScanSucceeded = true
        group.loadApps(unusedContext, fs, BatchTestStubAppManager, true)
        assertEquals(listOf("com.kept"), packageNames(group))
        assertFalse(group.appsScanSucceeded)
    }

    /** 验收：AS-63.1。扫描期间不锁已发布的成员快照，读者 1 秒内仍看到替换前的列表。 */
    @Test(timeout = 8000)
    fun reloadDoesNotLockThePublishedAppsSnapshot() {
        val groupPath = "/snap/g"
        val group = SnapGroup("g").detach(groupPath)
        keptApp(group, "com.kept")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val fs = ScriptedFileSystem()
        fs.onListDir = { path ->
            if (path == groupPath) {
                entered.countDown()
                if (!release.await(3, TimeUnit.SECONDS)) {
                    throw IllegalStateException("reload listDir was not released")
                }
                mutableListOf("com.example")
            } else {
                mutableListOf()
            }
        }
        val loader = thread(start = true, isDaemon = true, name = "reload-snapshot") {
            group.loadApps(unusedContext, fs, BatchTestStubAppManager, true)
        }
        assertTrue(entered.await(3, TimeUnit.SECONDS))
        val seen = AtomicReference<List<String>>()
        val reader = thread(start = true, isDaemon = true, name = "read-snapshot") {
            assertTrue(GroupMembershipResolver.containsPackage(group, "com.kept"))
            synchronized(group.apps) {
                seen.set(packageNames(group))
            }
        }
        reader.join(1000)
        assertFalse(reader.isAlive)
        assertEquals(listOf("com.kept"), seen.get())
        release.countDown()
        loader.join(3000)
        assertFalse(loader.isAlive)
        assertEquals(listOf("com.example"), packageNames(group))
        assertEquals(1, packageNames(group).count { it == "com.example" })
    }

    @After
    fun tearDown() {
        ArchivedApp.resetArchiveReaders()
        SnapGroup.resetInstalledAppInfo()
    }

    @Test
    fun forgedLatestManifestDoesNotRenameAnUninstalledApp() {
        val groupPath = "/snap/g"
        val packageDir = childPath(groupPath, "com.example")
        val group = SnapGroup("g").detach(groupPath)
        val fs = archiveGroupFs(groupPath, packageDir, listOf("old", "forged"))
        ArchivedApp.metaReader = { _, path ->
            if (path.contains("/forged/")) {
                testMeta("com.evil", makeTime = 2L)
            } else {
                testMeta("com.example", makeTime = 1L).apply { packageInfo.label = "Example" }
            }
        }
        val app = group.loadApps(unusedContext, fs, BatchTestStubAppManager, true).single()
        assertEquals("com.example", app.appInfo.packageName)
        assertEquals("Example", app.appInfo.archiveLabel)
        assertEquals(setOf("old"), app.archives.keys)
        assertFalse(app.archivesComplete)
    }

    @Test
    fun installedAppKeepsSystemPackageInfoWhenArchivesExist() {
        val groupPath = "/snap/g"
        val packageDir = childPath(groupPath, "com.example")
        val group = SnapGroup("g").detach(groupPath)
        val fs = archiveGroupFs(groupPath, packageDir, listOf("a"))
        ArchivedApp.metaReader = { _, _ ->
            testMeta("com.example").apply { packageInfo.label = "Example" }
        }
        val installed = allocateWithoutConstructor(PackageInfo::class.java).apply {
            packageName = "com.example"
        }
        val appManager = object : IAppManager by BatchTestStubAppManager {
            override fun getPackageInfo(packageName: String, flags: Int, userId: Int): PackageInfo? =
                installed.takeIf { packageName == "com.example" }
        }
        SnapGroup.installedAppInfo = { info ->
            AppInfo(BatchTestStubFileSystem, appManager, info.packageName, 0, "2.0", 2L)
                .apply { packageInfo = info }
        }
        val app = group.loadApps(unusedContext, fs, appManager, true).single()
        assertSame(installed, app.appInfo.packageInfo)
        assertNotSame(app.latestArchive!!.appInfo, app.appInfo)
        assertEquals("Example", app.appInfo.archiveLabel)
        assertEquals(childPath(groupPath, "com.example.png"), app.appInfo.archiveIconFile)
    }

    private fun archiveGroupFs(groupPath: String, packageDir: String, archives: List<String>): ScriptedFileSystem {
        val fs = ScriptedFileSystem()
        fs.onListDir = { path ->
            when (path) {
                groupPath -> mutableListOf("com.example")
                packageDir -> archives.toMutableList()
                else -> mutableListOf()
            }
        }
        fs.onFileType = { path ->
            if (path.endsWith("/${MetaInfoHelper.META_INFO_FILE_NAME}")) {
                IFileType.TYPE_FILE
            } else {
                IFileType.TYPE_DIR
            }
        }
        return fs
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(type: Class<T>): T {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe")
        field.isAccessible = true
        return unsafeClass.getMethod("allocateInstance", Class::class.java)
            .invoke(field.get(null), type) as T
    }

    private fun keptApp(group: SnapGroup, pkg: String): ArchivedApp {
        val app = ArchivedApp(group, "${group.detachedPath}/$pkg", "${group.detachedPath}/$pkg.png")
        app.archivesComplete = true
        app.appInfo = AppInfo(
            BatchTestStubFileSystem,
            BatchTestStubAppManager,
            pkg,
            group.detachedUserId ?: 0,
        )
        group.replaceApps(group.apps + app)
        return app
    }

    private fun packageNamesOf(apps: List<ArchivedApp>): List<String> =
        apps.map { java.nio.file.Paths.get(it.packageDir).fileName.toString() }
}
