package tiiehenry.android.app.snapshot.archive.restore

import org.junit.Assert.assertEquals
import org.junit.Test
import tiiehenry.android.app.snapshot.app.AppInfo
import tiiehenry.android.app.snapshot.archive.dataItemDir
import tiiehenry.android.app.snapshot.config.CompressItems
import tiiehenry.android.app.snapshot.main.launch.batch.BatchTestStubAppManager
import tiiehenry.android.app.snapshot.main.launch.batch.BatchTestStubFileSystem

/** 验收：AS-38.1、AS-38.2。中断的恢复留下的解压暂存目录在下次恢复前和 Root 连上后被清掉。 */
class ExtractScratchSweeperTest {
    private val uuid = "0f8fad5b-d9cb-469f-a165-70867728950e"
    private val other = "7c9e6679-7425-40de-944b-e07fc1f90ae7"

    @Test fun `parents cover every data directory a restore extracts next to`() {
        val app = AppInfo(BatchTestStubFileSystem, BatchTestStubAppManager, "com.example.app", 10)
        val items = listOf(
            CompressItems.COMPRESS_ITEM_USER, CompressItems.COMPRESS_ITEM_USER_DE, CompressItems.COMPRESS_ITEM_DATA,
            CompressItems.COMPRESS_ITEM_OBB, CompressItems.COMPRESS_ITEM_MEDIA,
        )
        val expected = items.map { app.dataItemDir(it)!!.substringBeforeLast('/') }.toSet()
        assertEquals(expected, ExtractScratchSweeper.parents(10).toSet())
    }

    @Test fun `a package sweep deletes only that package's leftovers`() {
        val listing = mapOf(
            "/data/user/0" to listOf(
                "com.example.app", ".com.example.app.extract-$uuid", ".com.example.app.backup-$uuid",
                ".com.example.other.extract-$other", ".com.example.app.extract-1",
            ),
            "/data/media/0/Android/data" to listOf(".com.example.app.extract-$other"),
        )
        val deleted = mutableListOf<String>()
        val outcome = ExtractScratchSweeper.sweep(
            ExtractScratchSweeper.parents(0), "com.example.app",
            listDir = { listing[it] ?: if (it.endsWith("/obb")) null else emptyList() },
            delete = { deleted += it; true },
        )
        val expected = listOf(
            "/data/user/0/.com.example.app.extract-$uuid",
            "/data/media/0/Android/data/.com.example.app.extract-$other",
        )
        assertEquals(expected, deleted)
        assertEquals(expected, outcome.deleted)
    }

    @Test fun `a full sweep takes every package and reports failures without stopping`() {
        val listing = mapOf(
            "/data/user_de/0" to listOf(".a.b.extract-$uuid", ".c.d.extract-$other", "a.b"),
        )
        val outcome = ExtractScratchSweeper.sweep(
            ExtractScratchSweeper.parents(0), null,
            listDir = { listing[it] ?: throw IllegalStateException(it) },
            delete = { path -> if (path.contains(".a.b.")) throw IllegalStateException(path) else true },
        )
        assertEquals(listOf("/data/user_de/0/.c.d.extract-$other"), outcome.deleted)
        assertEquals(listOf("/data/user_de/0/.a.b.extract-$uuid"), outcome.failed)
    }

    @Test fun `user ids come only from plain non-negative numbers`() {
        assertEquals(listOf(0, 10), ExtractScratchSweeper.userIds(listOf("0", "10", "0", "-1", "01", "x", "10a")))
    }
}
