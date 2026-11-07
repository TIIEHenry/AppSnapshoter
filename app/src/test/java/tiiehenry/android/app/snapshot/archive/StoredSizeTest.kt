package tiiehenry.android.app.snapshot.archive

import org.junit.Assert.assertEquals
import org.junit.Test
import tiiehenry.android.app.snapshot.app.AppInfo
import tiiehenry.android.app.snapshot.archive.bean.MetaDataItem
import tiiehenry.android.app.snapshot.archive.bean.MetaInfo
import tiiehenry.android.app.snapshot.archive.bean.MetaPackageInfo
import tiiehenry.android.app.snapshot.main.launch.batch.BatchTestStubAppManager
import tiiehenry.android.app.snapshot.main.launch.batch.BatchTestStubFileSystem

/** 验收：r03-6。 */
class StoredSizeTest {
    private fun item(name: String, size: Long) = MetaDataItem().apply { this.name = name; targetSize = size }

    private fun archive(name: String, versionCode: Long, digest: String?, data: List<Long>, extras: List<Long>): ArchiveItem {
        val pkg = MetaPackageInfo("A", "com.a", versionCode, "1", 0L, 0, 0L, 100L).apply { apkDigest = digest }
        val meta = MetaInfo(pkg, 0, "", listOf("apk.json"), null, emptyList(), 0L, false)
        return ArchiveItem(
            meta, AppInfo(BatchTestStubFileSystem, BatchTestStubAppManager, "com.a", 0), name, "/g/com.a/$name",
            data.mapIndexed { i, s -> item("d$i", s) },
            extras.mapIndexed { i, s -> item("e$i", s) to "/sdcard/e$i" }.toMap(),
        )
    }

    @Test fun `data items, extra items and each shared APK once are counted`() {
        val a = archive("a", 1L, "x", listOf(10, 20), listOf(5))
        val b = archive("b", 1L, "x", listOf(1), emptyList())
        val c = archive("c", 2L, "y", emptyList(), listOf(7))
        val apkSizes = mapOf("100-x" to 1000L, "100-y" to 2000L)
        var reads = 0
        val total = MetaInfoHelper.storedSize(listOf(a, b, c)) { archive ->
            reads++
            apkSizes[SharedApks.stem(archive.metaInfo.packageInfo)]?.let { item("apk", it) }
        }
        assertEquals(10 + 20 + 5 + 1 + 7 + 1000L + 2000L, total)
        assertEquals(2, reads)
    }

    @Test fun `snapshot whose shared APK is missing counts only its own items`() {
        val a = archive("a", 1L, null, listOf(3), listOf(4))
        assertEquals(7L, MetaInfoHelper.storedSize(listOf(a)) { null })
    }
}
