package tiiehenry.android.app.snapshot.archive.manage

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.app.snapshot.archive.ArchiveItem
import tiiehenry.android.app.snapshot.archive.MemoryArchiveFs
import tiiehenry.android.app.snapshot.archive.MetaInfoHelper
import tiiehenry.android.app.snapshot.archive.SnapshotManifests
import tiiehenry.android.app.snapshot.archive.bean.MetaInfo
import tiiehenry.android.app.snapshot.archive.bean.MetaPackageInfo
import tiiehenry.android.app.snapshot.app.AppInfo
import tiiehenry.android.app.snapshot.group.ArchivedApp
import tiiehenry.android.app.snapshot.group.SnapGroup
import tiiehenry.android.app.snapshot.main.launch.batch.BatchTestStubAppManager
import tiiehenry.android.app.snapshot.main.launch.batch.BatchTestStubFileSystem

/** 验收：AS-41.1、AS-41.2。 */
class DeleteLockedOnDiskTest {
    private val fs = MemoryArchiveFs().install()
    private val dir = "/g/com.a/20261107_150000_000"
    private val manifest = "$dir/${MetaInfoHelper.META_INFO_FILE_NAME}"
    private var cleanups = 0

    @After fun reset() = MetaInfoHelper.resetTextIo()

    private fun seed(locked: Boolean, name: String = MetaInfoHelper.META_INFO_FILE_NAME) {
        fs.mkdirs(dir)
        fs.write("$dir/$name", "{\"formatVersion\":1,\"packageInfo\":{\"packageName\":\"com.a\"},\"locked\":$locked}")
    }

    private fun delete() = deleteUnlockedSnapshot(fs, dir) { cleanups++ }

    @Test fun `a snapshot locked on disk is kept whatever the caller's copy says`() {
        seed(locked = true)
        assertEquals(ArchiveMutation.Locked, delete())
        assertTrue(fs.exists(manifest))
        assertEquals(0, cleanups)
    }

    @Test fun `a snapshot unlocked on disk is deleted even if the caller's copy still says locked`() {
        seed(locked = false)
        assertEquals(ArchiveMutation.Done(true), delete())
        assertFalse(fs.exists(dir))
        assertEquals(1, cleanups)
    }

    @Test fun `the backup left by an interrupted lock update counts`() {
        seed(locked = true, name = SnapshotManifests.BACKUP_NAME)
        assertEquals(ArchiveMutation.Locked, delete())
        assertTrue(fs.exists(dir))
    }

    @Test fun `an unreadable manifest keeps the snapshot and reports a failed delete`() {
        fs.mkdirs(dir)
        fs.write(manifest, "{not json")
        assertEquals(ArchiveMutation.Done(false), delete())
        assertTrue(fs.exists(manifest))
        assertEquals(0, cleanups)
    }

    @Test fun `a lock toggle reaches every in-memory copy of the snapshot`() {
        val group = SnapGroup("g1")
        fun copy(path: String) = ArchiveItem(
            MetaInfo(MetaPackageInfo("A", "com.a", 1L, "1", 0L, 0, 0L, 0L), 0, "", emptyList(), null, emptyList(), 1L, false),
            AppInfo(BatchTestStubFileSystem, BatchTestStubAppManager, "com.a"),
            path.substringAfterLast('/'),
            path,
            emptyList(),
        )
        val gridCopy = copy(dir)
        val timelineCopy = copy(dir)
        val other = copy("/g/com.a/other")
        val older = ArchivedApp(group, "/g/com.a", "/g/com.a.png").apply { replaceArchives(mapOf(gridCopy.name to gridCopy)) }
        val newer = ArchivedApp(group, "/g/com.a", "/g/com.a.png").apply {
            replaceArchives(mapOf(timelineCopy.name to timelineCopy, other.name to other))
        }

        assertEquals(2, markArchiveLocked(listOf(older, newer), dir, true))
        assertTrue(gridCopy.metaInfo.isLocked)
        assertTrue(timelineCopy.metaInfo.isLocked)
        assertFalse(other.metaInfo.isLocked)
    }
}
