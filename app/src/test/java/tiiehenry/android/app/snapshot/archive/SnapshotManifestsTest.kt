package tiiehenry.android.app.snapshot.archive

import com.alibaba.fastjson2.JSON
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.app.snapshot.archive.bean.MetaInfo
import tiiehenry.android.app.snapshot.archive.bean.MetaPackageInfo
import tiiehenry.android.snapshot.file.IFileSystem
import java.io.IOException

// 验收：AS-29.1、AS-29.2。
class SnapshotManifestsTest {
    private val fs = MemoryArchiveFs().install()
    private val dir = "/g/com.a/20260101_000000_000"
    private val manifest = "$dir/${MetaInfoHelper.META_INFO_FILE_NAME}"
    private val temp = "$dir/${SnapshotManifests.TEMP_NAME}"
    private val backup = "$dir/${SnapshotManifests.BACKUP_NAME}"

    @After fun reset() = MetaInfoHelper.resetTextIo()

    private fun seed(text: String) {
        fs.mkdirs(dir)
        fs.write(manifest, text)
    }

    private fun manifestJson(formatVersion: Int? = 1, extra: String = ""): String {
        val version = formatVersion?.let { "\"formatVersion\":$it," } ?: ""
        return "{$version\"packageInfo\":{\"packageName\":\"com.a\",\"versionCode\":3,\"size\":9," +
            "\"apkDigest\":\"ab\",\"futurePkgField\":\"p\"},\"makeTime\":5,\"locked\":false$extra}"
    }

    @Test fun `locking patches only the flag and keeps fields this version does not model`() {
        seed(manifestJson(extra = ",\"futureField\":{\"k\":[1,2]}"))
        val result = SnapshotManifests.setLocked(fs, dir, true)
        assertTrue(result is ManifestUpdate.Updated)
        assertTrue((result as ManifestUpdate.Updated).meta.isLocked)
        val written = JSON.parseObject(fs.read(manifest))
        assertEquals(true, written.getBoolean("locked"))
        assertEquals(1, written.getIntValue("formatVersion"))
        assertEquals(listOf(1, 2), written.getJSONObject("futureField").getJSONArray("k").toList())
        assertEquals("p", written.getJSONObject("packageInfo").getString("futurePkgField"))
        assertEquals("ab", written.getJSONObject("packageInfo").getString("apkDigest"))
        assertFalse(fs.exists(temp))
        assertFalse(fs.exists(backup))
    }

    @Test fun `manifest without a format version stays version 0 after an update`() {
        seed(manifestJson(formatVersion = null))
        assertTrue(SnapshotManifests.setLocked(fs, dir, true) is ManifestUpdate.Updated)
        assertFalse(JSON.parseObject(fs.read(manifest)).containsKey("formatVersion"))
    }

    @Test fun `manifest of a newer format is never rewritten`() {
        val original = manifestJson(formatVersion = SnapshotManifests.FORMAT_VERSION + 1)
        seed(original)
        val result = SnapshotManifests.setLocked(fs, dir, true)
        assertEquals(ManifestUpdate.NewerFormat(SnapshotManifests.FORMAT_VERSION + 1), result)
        assertEquals(original, fs.read(manifest))
        assertFalse(fs.exists(temp))
    }

    @Test fun `temp write failure leaves the manifest byte for byte`() {
        val original = manifestJson()
        seed(original)
        MetaInfoHelper.writeText = { _, path, _ -> throw IOException(path) }
        assertEquals(ManifestUpdate.Failed, SnapshotManifests.setLocked(fs, dir, true))
        assertEquals(original, fs.read(manifest))
        assertFalse(fs.exists(temp))
        assertFalse(fs.exists(backup))
    }

    @Test fun `short temp write is detected before the swap`() {
        val original = manifestJson()
        seed(original)
        MetaInfoHelper.writeText = { _, path, text -> fs.write(path, text.take(10)) }
        assertEquals(ManifestUpdate.Failed, SnapshotManifests.setLocked(fs, dir, true))
        assertEquals(original, fs.read(manifest))
        assertFalse(fs.exists(temp))
    }

    @Test fun `failure to move the manifest aside leaves it unchanged`() {
        val original = manifestJson()
        seed(original)
        val failing = moveFailing { source, _ -> source == manifest }
        assertEquals(ManifestUpdate.Failed, SnapshotManifests.setLocked(failing, dir, true))
        assertEquals(original, fs.read(manifest))
        assertFalse(fs.exists(temp))
    }

    @Test fun `failure to move the new manifest in puts the old one back`() {
        val original = manifestJson()
        seed(original)
        val failing = moveFailing { source, _ -> source == temp }
        assertEquals(ManifestUpdate.Failed, SnapshotManifests.setLocked(failing, dir, true))
        assertEquals(original, fs.read(manifest))
        assertFalse(fs.exists(temp))
        assertFalse(fs.exists(backup))
    }

    @Test fun `unparsable manifest is not touched`() {
        seed("{\"packageInfo\":")
        assertEquals(ManifestUpdate.Failed, SnapshotManifests.setLocked(fs, dir, true))
        assertEquals("{\"packageInfo\":", fs.read(manifest))
    }

    @Test fun `recover restores the backup left between the two renames and drops the temp file`() {
        fs.mkdirs(dir)
        fs.write(backup, manifestJson())
        fs.write(temp, manifestJson(extra = ",\"x\":1"))
        assertTrue(SnapshotManifests.recover(fs, dir))
        assertEquals(manifestJson(), fs.read(manifest))
        assertFalse(fs.exists(temp))
        assertFalse(fs.exists(backup))
    }

    @Test fun `recover keeps the backup while the manifest does not parse`() {
        fs.mkdirs(dir)
        fs.write(manifest, "broken")
        fs.write(backup, manifestJson())
        assertTrue(SnapshotManifests.recover(fs, dir))
        assertTrue(fs.exists(backup))
    }

    @Test fun `new manifests carry the current format version`() {
        fs.mkdirs(dir)
        val meta = MetaInfo().apply { packageInfo = MetaPackageInfo().apply { packageName = "com.a" } }
        MetaInfoHelper.writePendingMetaInfo(fs, meta, dir)
        val written = JSON.parseObject(fs.read("$dir/${MetaInfoHelper.PENDING_META_INFO_FILE_NAME}"))
        assertEquals(SnapshotManifests.FORMAT_VERSION, written.getIntValue("formatVersion"))
    }

    private fun moveFailing(fails: (String, String) -> Boolean): IFileSystem = object : IFileSystem by fs {
        override fun move(sourcePath: String, targetPath: String): Boolean =
            if (fails(sourcePath, targetPath)) false else fs.move(sourcePath, targetPath)
    }
}
