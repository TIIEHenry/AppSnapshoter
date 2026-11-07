package tiiehenry.android.app.snapshot.group

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.app.snapshot.archive.MetaInfoHelper
import tiiehenry.android.app.snapshot.main.launch.batch.BatchTestStubAppManager
import tiiehenry.android.snapshot.fs.IFileType
import java.nio.file.Paths
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * 架构审查 r04-5：[SnapGroup.apps] 与 [ArchivedApp.archives] 整体替换发布。
 * 读者不加锁遍历时不抛 ConcurrentModificationException，看不到重载中途的半张表，手里的旧快照不会被改。
 */
class SnapshotPublicationTest {

    private val groupPath = "/snap/g"

    @After
    fun tearDown() {
        ArchivedApp.resetArchiveReaders()
        SnapGroup.resetInstalledAppInfo()
    }

    @Test
    fun heldSnapshotsStayUnchangedAcrossReloads() {
        val group = SnapGroup("g").detach(groupPath)
        var packages = listOf("com.a", "com.b")
        var archives = listOf("x")
        val fs = scriptedFs({ packages }, { archives })
        ArchivedApp.metaReader = { _, path -> testMeta(packageOfMetaPath(path)) }

        group.loadApps(unusedContext, fs, BatchTestStubAppManager, true)
        val heldApps = group.apps
        val heldArchives = heldApps.first().archives

        packages = listOf("com.c")
        archives = listOf("y")
        group.loadApps(unusedContext, fs, BatchTestStubAppManager, true)
        heldApps.first().loadArchives(fs, BatchTestStubAppManager, true)

        assertEquals(listOf("com.a", "com.b"), heldApps.map { packageOf(it) })
        assertEquals(listOf("com.c"), packageNames(group))
        assertNotSame(heldApps, group.apps)
        assertEquals(setOf("x"), heldArchives.keys)
        assertEquals(setOf("y"), heldApps.first().archives.keys)
    }

    @Test
    fun publishedSnapshotsRejectMutation() {
        val group = SnapGroup("g").detach(groupPath)
        val app = ArchivedApp(group, "$groupPath/com.a", "$groupPath/com.a.png")
        group.replaceApps(listOf(app))
        app.replaceArchives(emptyMap())
        @Suppress("UNCHECKED_CAST")
        val apps = group.apps as MutableList<ArchivedApp>
        assertThrows(UnsupportedOperationException::class.java) { apps.add(app) }
        @Suppress("UNCHECKED_CAST")
        val archives = app.archives as MutableMap<String, Any>
        assertThrows(UnsupportedOperationException::class.java) { archives.clear() }
    }

    @Test
    fun removeAppPublishesANewListWithoutTouchingTheOldOne() {
        val group = SnapGroup("g").detach(groupPath)
        val a = ArchivedApp(group, "$groupPath/com.a", "$groupPath/com.a.png")
        val b = ArchivedApp(group, "$groupPath/com.b", "$groupPath/com.b.png")
        group.replaceApps(listOf(a, b))
        val held = group.apps
        group.removeApp(a)
        assertEquals(listOf(a, b), held)
        assertEquals(listOf(b), group.apps)
    }

    @Test(timeout = 30_000)
    fun readersIteratingWithoutLocksNeverSeePartialLists() {
        val group = SnapGroup("g").detach(groupPath)
        val large = (1..20).map { "com.p$it" }
        val small = (1..5).map { "com.p$it" }
        val archiveNames = listOf("s1", "s2", "s3")
        val packages = AtomicReference(large)
        val fs = scriptedFs({ packages.get() }, { archiveNames })
        ArchivedApp.metaReader = { _, path -> testMeta(packageOfMetaPath(path)) }
        group.loadApps(unusedContext, fs, BatchTestStubAppManager, true)
        val pinned = group.apps.first()

        val done = AtomicBoolean(false)
        val failure = AtomicReference<Throwable>()
        val writer = thread(name = "group-reload") {
            try {
                repeat(300) { round ->
                    packages.set(if (round % 2 == 0) small else large)
                    group.loadApps(unusedContext, fs, BatchTestStubAppManager, true)
                    pinned.loadArchives(fs, BatchTestStubAppManager, true)
                }
            } catch (t: Throwable) {
                failure.compareAndSet(null, t)
            } finally {
                done.set(true)
            }
        }
        val readers = (1..2).map { index ->
            thread(name = "reader-$index") {
                try {
                    var reads = 0
                    while (!done.get() || reads < 100) {
                        val apps = group.apps
                        var count = 0
                        for (app in apps) {
                            count++
                            var archiveCount = 0
                            for (archive in app.archives.values) {
                                archiveCount++
                                archive.metaInfo.makeTime
                            }
                            check(archiveCount == archiveNames.size) {
                                "partial archives: $archiveCount of ${archiveNames.size}"
                            }
                        }
                        check(count == large.size || count == small.size) { "partial apps: $count" }
                        check(pinned.archives.size == archiveNames.size) {
                            "partial pinned archives: ${pinned.archives.size}"
                        }
                        reads++
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                }
            }
        }
        writer.join(25_000)
        readers.forEach { it.join(5_000) }
        assertTrue(!writer.isAlive && readers.none { it.isAlive })
        assertNull(failure.get()?.stackTraceToString(), failure.get())
    }

    private fun scriptedFs(
        packages: () -> List<String>,
        archives: () -> List<String>,
    ): ScriptedFileSystem {
        val fs = ScriptedFileSystem()
        fs.onListDir = { path ->
            if (path == groupPath) packages().toMutableList() else archives().toMutableList()
        }
        fs.onFileType = { path ->
            if (path.endsWith("/${MetaInfoHelper.META_INFO_FILE_NAME}")) IFileType.TYPE_FILE else IFileType.TYPE_DIR
        }
        return fs
    }

    private fun packageOf(app: ArchivedApp): String = Paths.get(app.packageDir).fileName.toString()

    private fun packageOfMetaPath(path: String): String =
        Paths.get(path).parent.parent.fileName.toString()
}
