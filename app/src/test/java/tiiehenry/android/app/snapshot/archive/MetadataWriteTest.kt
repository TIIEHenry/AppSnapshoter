package tiiehenry.android.app.snapshot.archive

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import com.alibaba.fastjson2.JSON
import tiiehenry.android.app.snapshot.archive.bean.MetaDataItem
import tiiehenry.android.app.snapshot.archive.bean.MetaInfo
import tiiehenry.android.app.snapshot.archive.bean.MetaPackageInfo
import tiiehenry.android.app.snapshot.archive.bean.MetaPermission
import tiiehenry.android.app.snapshot.archive.restore.RestorePreflight
import java.io.File
import java.io.IOException

// 验收：AS-16.1。
/** Paths here exist only behind the fake [IFileSystem]; java.io.File cannot reach them. */
class MetadataWriteTest {
    private val fs = MemoryArchiveFs().install()
    private val root = "/data/local/tmp/group/com.a/.snapshot-1.pending"

    @After fun reset() = MetaInfoHelper.resetTextIo()

    @Test fun `data descriptor write failure propagates instead of returning a filename`() {
        fs.mkdirs("/data/local/tmp/group/com.a")
        fs.write("/data/local/tmp/group/com.a/blocked", "occupied")
        assertThrows(IOException::class.java) {
            MetaInfoHelper.saveDataItem(fs, MetaDataItem().apply { name = "user" }, "/data/local/tmp/group/com.a/blocked")
        }
    }

    @Test fun `descriptor name that leaves the archive directory is not written`() {
        fs.mkdirs(root)
        assertThrows(IOException::class.java) {
            MetaInfoHelper.saveDataItem(fs, MetaDataItem().apply { name = "../evil" }, root)
        }
        assertTrue(fs.files.isEmpty())
    }

    @Test fun `nested descriptor name inside the archive directory is written`() {
        fs.mkdirs(root)
        val fileName = MetaInfoHelper.saveDataItem(fs, MetaDataItem().apply { name = "foo/bar" }, root)
        assertEquals("foo/bar.json", fileName)
        assertTrue("$root/foo/bar.json" in fs.files)
    }

    @Test fun `built-in descriptor name user is still written`() {
        fs.mkdirs(root)
        val fileName = MetaInfoHelper.saveDataItem(fs, MetaDataItem().apply { name = "user" }, root)
        assertEquals("user.json", fileName)
        assertTrue("$root/user.json" in fs.files)
    }

    @Test fun `pending manifest write failure propagates`() {
        assertThrows(IOException::class.java) { MetaInfoHelper.writePendingMetaInfo(fs, MetaInfo(), root) }
    }

    @Test fun `file source marker survives JSON and old descriptors default to directories`() {
        val source = MetaDataItem().apply { isSourceFile = true }
        assertTrue(JSON.parseObject(JSON.toJSONString(source), MetaDataItem::class.java).isSourceFile)
        assertFalse(JSON.parseObject("{}", MetaDataItem::class.java).isSourceFile)
    }

    /** 验收：r03-1。 */
    @Test fun `metadata written and validated only through the file system`() {
        assertFalse(File(root).exists())
        fs.mkdirs(root)
        val user = MetaDataItem("zstd", "user", "user.tar.zst", 10, 5, "abc", 1, 1, 3)
        MetaInfoHelper.saveDataItem(fs, user, root)
        MetaInfoHelper.writePermissions(fs, listOf(MetaPermission()), root)
        val pkg = MetaPackageInfo("A", "com.a", 1L, "1", 0L, 0, 0L, 0L)
        val meta = MetaInfo(pkg, 0, "", listOf("user.json"), null, emptyList(), 1L, false)
        meta.permissionsState = MetaInfoHelper.SIDE_STATE_SAVED
        MetaInfoHelper.writePendingMetaInfo(fs, meta, root)

        val read = MetaInfoHelper.read(fs, "$root/${MetaInfoHelper.PENDING_META_INFO_FILE_NAME}")!!
        val plan = RestorePreflight.prepare(
            read, root, "/data/local/tmp/group/com.a", null, false,
            readItem = { name, dir -> MetaInfoHelper.readDataItem(fs, name, dir) },
            verifyFile = { _, _ -> true },
            checkPermissions = true,
            readPermissions = { MetaInfoHelper.readPermissions(fs, it) },
        )
        assertEquals(listOf("user"), plan.dataItems.map { it.name })
        assertEquals(1, plan.permissions!!.size)
        assertEquals(listOf(user.name), MetaInfoHelper.readDataItems(fs, listOf("user.json", "missing.json"), root).map { it.name })
    }

    @Test fun `shared APK descriptor is read from the version directory through the file system`() {
        val pkg = MetaPackageInfo("A", "com.a", 7L, "1", 0L, 0, 0L, 42L).apply { apkDigest = "ABC" }
        val apkDir = SharedApks.dir("/g/com.a", 7L)
        fs.mkdirs(apkDir)
        MetaInfoHelper.saveDataItem(fs, MetaDataItem().apply { name = "42-abc"; targetSize = 9 }, apkDir)
        val meta = MetaInfo().apply { packageInfo = pkg }
        val apk = MetaInfoHelper.readSharedApkDataItem(fs, meta, "/g/com.a")!!
        assertEquals("apk", apk.name)
        assertEquals(9L, apk.targetSize)
        assertEquals("/g/com.a/apks/7", apkDir)
    }
}
