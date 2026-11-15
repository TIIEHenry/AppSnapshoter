package tiiehenry.android.app.snapshot.archive.restore

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.app.snapshot.app.AppInfo
import tiiehenry.android.app.snapshot.archive.ArchiveItem
import tiiehenry.android.app.snapshot.archive.bean.MetaInfo
import tiiehenry.android.app.snapshot.archive.bean.MetaPackageInfo
import tiiehenry.android.app.snapshot.group.ArchivedApp
import tiiehenry.android.app.snapshot.group.SnapGroup
import tiiehenry.android.app.snapshot.main.launch.batch.BatchTestStubAppManager
import tiiehenry.android.app.snapshot.main.launch.batch.BatchTestStubFileSystem
import tiiehenry.android.app.snapshot.main.launch.batch.GroupBatchRestorePlanner
import tiiehenry.android.app.snapshot.main.launch.batch.RestoreRecord
import tiiehenry.android.app.snapshot.main.launch.batch.RestoreRecordWriter

/** 验收：AS-03.3、AS-03.4。 */
class RestoreCompletionOrderTest {
    private fun appWithLatest(makeTime: Long): Pair<ArchivedApp, ArchiveItem> {
        val app = ArchivedApp(SnapGroup("g"), "/data/com.a", "/icons/com.a.png")
        app.appInfo = AppInfo(BatchTestStubFileSystem, BatchTestStubAppManager, "com.a", 0)
        val pkg = MetaPackageInfo("A", "com.a", 1L, "1.0", 0L, 0, 0L, 0L)
        val meta = MetaInfo(pkg, 0, "", emptyList(), null, emptyList(), makeTime, false)
        val archive = ArchiveItem(meta, app.appInfo, "snap", "/data/com.a/snap", emptyList())
        app.replaceArchives(mapOf(archive.name to archive))
        return app to archive
    }

    @Test fun `side state failure after the data items still leaves the restore record`() {
        val (app, archive) = appWithLatest(1000L)
        var record: RestoreRecord? = null
        var writes = 0
        val failure = IllegalStateException("Failed to reset app ops")
        val thrown = assertThrows(IllegalStateException::class.java) {
            runBlocking {
                completeRestore(
                    recordRestore = true,
                    writeRecord = { writes++; record = RestoreRecordWriter.recordOf(archive, 1L) },
                ) { throw failure }
            }
        }
        assertSame(failure, thrown)
        assertEquals(1, writes)
        assertNotNull(record)
        assertEquals(archive.metaInfo.makeTime, record!!.archiveMakeTime)
        assertFalse(GroupBatchRestorePlanner.needsRestoreSinceLast(app, record))
    }

    @Test fun `SSAID warning is returned after the record is written`() = runBlocking {
        val events = mutableListOf<String>()
        val warnings = completeRestore(true, writeRecord = { events += "record" }) {
            events += "side"
            restoreSsaid("abc") { false }
        }
        assertEquals(listOf("record", "side"), events)
        assertEquals(listOf(RestoreWarning.SSAID_RESTORE_FAILED), warnings)
    }

    @Test fun `restore without recording skips the record but still restores side state`() = runBlocking {
        var wrote = false
        var side = false
        val warnings = completeRestore(false, writeRecord = { wrote = true }) { side = true; emptyList() }
        assertFalse(wrote)
        assertTrue(side)
        assertTrue(warnings.isEmpty())
    }

    @Test fun `without a record the app stays in the since-last-restore scope`() {
        val (app, _) = appWithLatest(1000L)
        assertTrue(GroupBatchRestorePlanner.needsRestoreSinceLast(app, null))
    }

    private fun fullMeta() = MetaInfo(
        MetaPackageInfo("A", "com.a", 1L, "1.0", 0L, 0, 0L, 0L), 0, "",
        listOf("apk.json", "user.json", "user_de.json", "media.json"),
        mapOf("notes.json" to "/sdcard/notes"), emptyList(), 1000L, false,
    )

    /** 验收：r03-4。 */
    @Test fun `advanced restore of a subset does not write the record`() = runBlocking {
        val (app, archive) = appWithLatest(1000L)
        val covered = coversAllSnapshotItems(fullMeta(), setOf("media", "notes"))
        assertFalse(covered)
        var record: RestoreRecord? = null
        completeRestore(covered, writeRecord = { record = RestoreRecordWriter.recordOf(archive, 1L) }) { emptyList() }
        assertEquals(null, record)
        assertTrue(GroupBatchRestorePlanner.needsRestoreSinceLast(app, record))
    }

    /** 验收：AS-03.4。数据项和额外项都选中时写记录，不论是否包含 APK。 */
    @Test fun `advanced restore of every data item writes the record without the apk`() = runBlocking {
        val (app, archive) = appWithLatest(1000L)
        val dataAndExtras = setOf("user", "user_de", "media", "notes")
        assertTrue(coversAllSnapshotItems(fullMeta(), dataAndExtras))
        assertTrue(coversAllSnapshotItems(fullMeta(), dataAndExtras + "apk"))
        var record: RestoreRecord? = null
        completeRestore(
            coversAllSnapshotItems(fullMeta(), dataAndExtras),
            writeRecord = { record = RestoreRecordWriter.recordOf(archive, 1L) },
        ) { emptyList() }
        assertNotNull(record)
        assertFalse(GroupBatchRestorePlanner.needsRestoreSinceLast(app, record))
    }
}
