package tiiehenry.android.app.snapshot.group

import com.alibaba.fastjson2.JSON
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import tiiehenry.android.app.snapshot.archive.MemoryArchiveFs
import tiiehenry.android.app.snapshot.archive.MetaInfoHelper
import tiiehenry.android.app.snapshot.archive.SnapshotManifests
import tiiehenry.android.app.snapshot.main.launch.batch.BatchTestStubAppManager

// 验收：AS-29.3。
class ArchivedAppManifestLoadTest {
    private val packageDir = "/g/com.example"
    private val fs = MemoryArchiveFs().install()

    @Before fun setUp() = ArchivedApp.resetArchiveReaders()

    @After fun tearDown() {
        ArchivedApp.resetArchiveReaders()
        MetaInfoHelper.resetTextIo()
    }

    private fun app() = ArchivedApp(SnapGroup("g").detach("/g"), packageDir, "$packageDir.png")

    @Test fun `unparsable manifest leaves the archive table incomplete`() {
        fs.mkdirs(childPath(packageDir, "a"))
        fs.write(childPath(childPath(packageDir, "a"), MetaInfoHelper.META_INFO_FILE_NAME), JSON.toJSONString(testMeta("com.example")))
        fs.mkdirs(childPath(packageDir, "b"))
        fs.write(childPath(childPath(packageDir, "b"), MetaInfoHelper.META_INFO_FILE_NAME), "{\"packageInfo\":")
        val app = app()
        ArchivedApp.metaReader = { f, path -> SnapshotManifests.parseOrNull(f, path) }
        app.loadArchives(fs, BatchTestStubAppManager, false)
        assertEquals(setOf("a"), app.archives.keys)
        assertFalse(app.archivesComplete)
    }

    @Test fun `pending and reserved directories are skipped without making the table incomplete`() {
        fs.mkdirs(childPath(packageDir, ".snapshot-1.pending"))
        fs.mkdirs(childPath(packageDir, "apks/3"))
        fs.mkdirs(childPath(packageDir, "instances"))
        val app = app()
        app.loadArchives(fs, BatchTestStubAppManager, false)
        assertTrue(app.archives.isEmpty())
        assertTrue(app.archivesComplete)
    }

    @Test fun `backup left by an interrupted lock update keeps the archive listed`() {
        val dir = childPath(packageDir, "a")
        fs.mkdirs(dir)
        fs.write(childPath(dir, SnapshotManifests.BACKUP_NAME), JSON.toJSONString(testMeta("com.example", makeTime = 7L)))
        val app = app()
        app.loadArchives(fs, BatchTestStubAppManager, false)
        assertEquals(7L, app.archives.getValue("a").metaInfo.makeTime)
        assertFalse(fs.exists(childPath(dir, MetaInfoHelper.META_INFO_FILE_NAME)))
    }
}
