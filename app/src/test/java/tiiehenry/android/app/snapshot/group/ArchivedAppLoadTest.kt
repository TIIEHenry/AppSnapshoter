package tiiehenry.android.app.snapshot.group
// 验收：AS-09.5。

import com.alibaba.fastjson2.JSON
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import tiiehenry.android.app.snapshot.archive.MemoryArchiveFs
import tiiehenry.android.app.snapshot.archive.MetaInfoHelper
import tiiehenry.android.app.snapshot.archive.bean.MetaDataItem
import tiiehenry.android.app.snapshot.main.launch.batch.BatchTestStubAppManager
import tiiehenry.android.snapshot.fs.IFileType

/** 验收：AS-08.1。 */
class ArchivedAppLoadTest {

    @Before
    fun setUp() {
        ArchivedApp.resetArchiveReaders()
    }

    @After
    fun tearDown() {
        ArchivedApp.resetArchiveReaders()
    }

    @Test
    fun secondArchiveFileTypeFailureKeepsFirstAndThird() {
        val packageDir = "/snap/g/com.example"
        val app = archivedApp(packageDir)
        val fs = archiveFs(packageDir, listOf("a", "b", "c")) { path ->
            if (path == childPath(packageDir, "b")) throw IllegalStateException("fileType")
            if (path.endsWith("/${MetaInfoHelper.META_INFO_FILE_NAME}")) {
                IFileType.TYPE_FILE
            } else {
                IFileType.TYPE_DIR
            }
        }
        ArchivedApp.metaReader = { _, _ -> testMeta("com.example") }
        app.loadArchives(fs, BatchTestStubAppManager, false)
        assertEquals(listOf("a", "c"), app.archives.keys.toList())
        assertFalse(app.archivesComplete)
    }

    @Test
    fun secondArchiveReadDataItemsFailureKeepsFirstAndThird() {
        val packageDir = "/snap/g/com.example"
        val app = archivedApp(packageDir)
        val fs = archiveFs(packageDir, listOf("a", "b", "c")) { path ->
            if (path.endsWith("/${MetaInfoHelper.META_INFO_FILE_NAME}")) {
                IFileType.TYPE_FILE
            } else {
                IFileType.TYPE_DIR
            }
        }
        ArchivedApp.metaReader = { _, _ -> testMeta("com.example", dataItems = listOf("data.json")) }
        ArchivedApp.dataItemsReader = { _, _, dir ->
            if (dir == childPath(packageDir, "b")) throw IllegalStateException("items")
            emptyList()
        }
        app.loadArchives(fs, BatchTestStubAppManager, false)
        assertEquals(listOf("a", "c"), app.archives.keys.toList())
        assertFalse(app.archives.containsKey("b"))
        assertFalse(app.archivesComplete)
    }

    @Test
    fun extraItemFailureKeepsTheOtherKeys() {
        val packageDir = "/snap/g/com.example"
        val app = archivedApp(packageDir)
        val fs = archiveFs(packageDir, listOf("a")) { path ->
            if (path.endsWith("/${MetaInfoHelper.META_INFO_FILE_NAME}")) {
                IFileType.TYPE_FILE
            } else {
                IFileType.TYPE_DIR
            }
        }
        ArchivedApp.metaReader = { _, _ ->
            testMeta(
                "com.example",
                extraItems = linkedMapOf("ok.json" to "kept", "bad.json" to "drop"),
            )
        }
        ArchivedApp.extraItemReader = { _, name, _ ->
            if (name == "bad.json") throw IllegalStateException("bad")
            MetaDataItem().apply { this.name = name }
        }
        app.loadArchives(fs, BatchTestStubAppManager, false)
        val extra = app.archives.getValue("a").extraItems
        assertEquals(setOf("kept"), extra.values.toSet())
        assertEquals("ok.json", extra.keys.single().name)
        assertTrue(app.archivesComplete)
    }

    @Test
    fun incompleteArchivesAreRereadWithoutDuplicatingThePackage() {
        val groupPath = "/snap/g"
        val packageDir = childPath(groupPath, "com.example")
        val group = SnapGroup("g").detach(groupPath)
        var groupLists = 0
        var packageLists = 0
        var failSecond = true
        val fs = ScriptedFileSystem()
        fs.onListDir = { path ->
            when (path) {
                groupPath -> {
                    groupLists++
                    mutableListOf("com.example")
                }
                packageDir -> {
                    packageLists++
                    mutableListOf("a", "b", "c")
                }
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
        ArchivedApp.metaReader = { _, _ -> testMeta("com.example", dataItems = listOf("data.json")) }
        ArchivedApp.dataItemsReader = { _, _, dir ->
            if (failSecond && dir == childPath(packageDir, "b")) {
                throw IllegalStateException("items")
            }
            emptyList()
        }
        val first = group.loadApps(unusedContext, fs, BatchTestStubAppManager, true)
        val app = first.single()
        assertEquals(setOf("a", "c"), app.archives.keys)
        assertFalse(app.archivesComplete)
        assertEquals(1, groupLists)
        assertEquals(1, packageLists)

        failSecond = false
        val second = group.loadApps(unusedContext, fs, BatchTestStubAppManager, false)
        assertSame(app, second.single())
        assertEquals(setOf("a", "b", "c"), app.archives.keys)
        assertTrue(app.archivesComplete)
        assertEquals(1, group.apps.size)
        assertEquals(1, groupLists)
        assertEquals(2, packageLists)

        val third = group.loadApps(unusedContext, fs, BatchTestStubAppManager, false)
        assertSame(app, third.single())
        assertEquals(1, groupLists)
        assertEquals(2, packageLists)
    }

    @Test
    fun packageListingFailureStillAddsIncompleteAppAndReloadFillsIt() {
        val groupPath = "/snap/g"
        val packageDir = childPath(groupPath, "com.example")
        val group = SnapGroup("g").detach(groupPath)
        var packageLists = 0
        val fs = ScriptedFileSystem()
        fs.onListDir = { path ->
            when (path) {
                groupPath -> mutableListOf("com.example")
                packageDir -> {
                    packageLists++
                    if (packageLists == 1) throw IllegalStateException("list")
                    mutableListOf("a")
                }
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
        ArchivedApp.metaReader = { _, _ -> testMeta("com.example") }
        val first = group.loadApps(unusedContext, fs, BatchTestStubAppManager, true)
        val app = first.single()
        assertTrue(app.archives.isEmpty())
        assertFalse(app.archivesComplete)
        val second = group.loadApps(unusedContext, fs, BatchTestStubAppManager, false)
        assertSame(app, second.single())
        assertEquals(setOf("a"), app.archives.keys)
        assertTrue(app.archivesComplete)
        assertEquals(2, packageLists)
    }

    @Test
    fun manifestNamingAnotherPackageIsSkippedAndDoesNotRenameTheApp() {
        val packageDir = "/snap/g/com.example"
        val app = archivedApp(packageDir)
        val fs = archiveFs(packageDir, listOf("old", "forged")) { path ->
            if (path.endsWith("/${MetaInfoHelper.META_INFO_FILE_NAME}")) {
                IFileType.TYPE_FILE
            } else {
                IFileType.TYPE_DIR
            }
        }
        ArchivedApp.metaReader = { _, path ->
            if (path.contains("/forged/")) {
                testMeta("com.evil", makeTime = 2L)
            } else {
                testMeta("com.example", makeTime = 1L)
            }
        }
        app.loadArchives(fs, BatchTestStubAppManager, false)
        assertEquals(listOf("old"), app.archives.keys.toList())
        assertFalse(app.archivesComplete)
        assertEquals("com.example", app.latestArchive!!.appInfo.packageName)
        assertEquals("com.example", app.appInfo.packageName)
    }

    @Test
    fun manifestWithoutPackageInfoIsSkipped() {
        val packageDir = "/snap/g/com.example"
        val app = archivedApp(packageDir)
        val fs = archiveFs(packageDir, listOf("a")) { path ->
            if (path.endsWith("/${MetaInfoHelper.META_INFO_FILE_NAME}")) {
                IFileType.TYPE_FILE
            } else {
                IFileType.TYPE_DIR
            }
        }
        ArchivedApp.metaReader = { _, _ -> testMeta("com.example").apply { packageInfo = null } }
        app.loadArchives(fs, BatchTestStubAppManager, false)
        assertTrue(app.archives.isEmpty())
        assertFalse(app.archivesComplete)
        assertFalse(app.hasAppInfo())
    }

    @Test
    fun descriptorsAreReadThroughTheFileSystemOnly() {
        val packageDir = "/data/local/tmp/g/com.example"
        val archiveDir = childPath(packageDir, "a")
        val fs = MemoryArchiveFs().install()
        try {
            fs.mkdirs(archiveDir)
            val meta = testMeta(
                "com.example",
                dataItems = listOf("user.json"),
                extraItems = linkedMapOf("extra.json" to "/sdcard/notes"),
            )
            fs.write(childPath(archiveDir, MetaInfoHelper.META_INFO_FILE_NAME), JSON.toJSONString(meta))
            fs.write(childPath(archiveDir, "user.json"), JSON.toJSONString(MetaDataItem().apply { name = "user" }))
            fs.write(childPath(archiveDir, "extra.json"), JSON.toJSONString(MetaDataItem().apply { name = "extra" }))

            val app = archivedApp(packageDir)
            app.loadArchives(fs, BatchTestStubAppManager, false)

            val archive = app.archives.getValue("a")
            assertEquals(listOf("user"), archive.dataItems.map { it.name })
            assertEquals(mapOf("extra" to "/sdcard/notes"), archive.extraItems.mapKeys { it.key.name })
            assertTrue(app.archivesComplete)
        } finally {
            MetaInfoHelper.resetTextIo()
        }
    }

    @Test
    fun manifestMatchesOnlyItsOwnPackageDirectory() {
        assertTrue(ArchivedApp.manifestMatchesPackageDir(testMeta("com.example"), "/snap/g/com.example"))
        assertFalse(ArchivedApp.manifestMatchesPackageDir(testMeta("com.evil"), "/snap/g/com.example"))
        assertFalse(ArchivedApp.manifestMatchesPackageDir(testMeta("com.example"), "/snap/g/com.example.x"))
        assertEquals("com.example", ArchivedApp.packageNameOfDir("/snap/g/com.example"))
    }

    /** 验收：AS-09。包目录读不到时保留已发布存档，完整性为假。 */
    @Test
    fun packageDirNullKeepsPublishedArchives() {
        val packageDir = "/snap/g/com.example"
        val app = archivedApp(packageDir)
        val fs = archiveFs(packageDir, listOf("a")) { path ->
            if (path.endsWith("/${MetaInfoHelper.META_INFO_FILE_NAME}")) {
                IFileType.TYPE_FILE
            } else {
                IFileType.TYPE_DIR
            }
        }
        ArchivedApp.metaReader = { _, _ -> testMeta("com.example") }
        app.loadArchives(fs, BatchTestStubAppManager, false)
        assertEquals(listOf("a"), app.archives.keys.toList())
        assertTrue(app.archivesComplete)
        fs.onListDirOrNull = { null }
        app.loadArchives(fs, BatchTestStubAppManager, true)
        assertEquals(listOf("a"), app.archives.keys.toList())
        assertFalse(app.archivesComplete)
    }

    /** 验收：AS-09。条目类型读不出时不替换已发布存档表。 */
    @Test
    fun unreadableArchiveEntryDoesNotReplacePublishedArchives() {
        val packageDir = "/snap/g/com.example"
        val app = archivedApp(packageDir)
        val fs = archiveFs(packageDir, listOf("a")) { path ->
            if (path.endsWith("/${MetaInfoHelper.META_INFO_FILE_NAME}")) {
                IFileType.TYPE_FILE
            } else {
                IFileType.TYPE_DIR
            }
        }
        ArchivedApp.metaReader = { _, _ -> testMeta("com.example") }
        app.loadArchives(fs, BatchTestStubAppManager, false)
        fs.onFileType = { IFileType.TYPE_OTHER }
        app.loadArchives(fs, BatchTestStubAppManager, true)
        assertEquals(listOf("a"), app.archives.keys.toList())
        assertFalse(app.archivesComplete)
    }

    /** 验收：AS-09。清单读失败时完整性为假。 */
    @Test
    fun unreadableManifestMarksArchivesIncomplete() {
        val packageDir = "/snap/g/com.example"
        val app = archivedApp(packageDir)
        val fs = archiveFs(packageDir, listOf("a")) { path ->
            if (path.endsWith("/${MetaInfoHelper.META_INFO_FILE_NAME}")) {
                IFileType.TYPE_FILE
            } else {
                IFileType.TYPE_DIR
            }
        }
        ArchivedApp.metaReader = { _, _ -> null }
        app.loadArchives(fs, BatchTestStubAppManager, false)
        assertTrue(app.archives.isEmpty())
        assertFalse(app.archivesComplete)
    }

    /** 验收：AS-09。点开头的暂存目录不影响完整性。 */
    @Test
    fun pendingSnapshotDirDoesNotAffectCompleteness() {
        val packageDir = "/snap/g/com.example"
        val app = archivedApp(packageDir)
        val fs = archiveFs(packageDir, listOf("a", ".snapshot-1.pending")) { path ->
            if (path.endsWith("/${MetaInfoHelper.META_INFO_FILE_NAME}")) {
                IFileType.TYPE_FILE
            } else {
                IFileType.TYPE_DIR
            }
        }
        ArchivedApp.metaReader = { _, _ -> testMeta("com.example") }
        app.loadArchives(fs, BatchTestStubAppManager, false)
        assertEquals(listOf("a"), app.archives.keys.toList())
        assertTrue(app.archivesComplete)
    }

    private fun archivedApp(packageDir: String): ArchivedApp {
        val group = SnapGroup("g").detach("/snap/g")
        return ArchivedApp(group, packageDir, "$packageDir.png")
    }

    private fun archiveFs(
        packageDir: String,
        names: List<String>,
        fileType: (String) -> Int,
    ): ScriptedFileSystem {
        val fs = ScriptedFileSystem()
        fs.onListDir = { path ->
            if (path == packageDir) names.toMutableList() else mutableListOf()
        }
        fs.onFileType = fileType
        return fs
    }
}
