package tiiehenry.android.app.snapshot.main.timeline

import kotlinx.coroutines.runBlocking
import tiiehenry.android.app.snapshot.archive.manage.ArchiveMutation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 验收：AS-12.1。 */
class TimelineBatchHelpersTest {

    @get:Rule val tmp = TemporaryFolder()

    private fun fileCopy(source: String, target: String, overwrite: Boolean): Boolean =
        runCatching { File(source).copyRecursively(File(target), overwrite) }.getOrDefault(false)

    @Test fun `exporting the same snapshot twice into one folder succeeds both times`() {
        val snapshot = tmp.newFolder("group", "pkg", "snap-1")
        File(snapshot, "meta-info.json").writeText("{}")
        File(snapshot, "data.tar.zst").writeText("payload")
        val target = File(tmp.root, "export/g/0/pkg/snap-1").path
        val copies = listOf(snapshot.path to target)

        assertTrue(copyExportArchives(copies, isCancelled = { false }, copyRecursively = ::fileCopy))
        assertTrue(copyExportArchives(copies, isCancelled = { false }, copyRecursively = ::fileCopy))
        assertEquals("payload", File(target, "data.tar.zst").readText())
    }

    @Test fun `a half finished earlier export is overwritten on retry`() {
        val snapshot = tmp.newFolder("src", "snap")
        File(snapshot, "meta-info.json").writeText("new")
        val target = tmp.newFolder("out", "snap")
        File(target, "meta-info.json").writeText("partial")

        assertTrue(copyExportArchives(listOf(snapshot.path to target.path), { false }, ::fileCopy))
        assertEquals("new", File(target, "meta-info.json").readText())
    }

    @Test fun `cancellation stops export before the next copy`() {
        var copied = 0
        val ok = copyExportArchives(
            listOf("a" to "x", "b" to "y"),
            isCancelled = { copied > 0 },
            copyRecursively = { _, _, _ -> copied++; true },
        )
        assertFalse(ok)
        assertEquals(1, copied)
    }

    @Test fun `several failed archives of one app count as one failure`() = runBlocking {
        val firstError = IllegalStateException("first")
        var created = 0
        val outcome = deleteEntryArchives(
            archives = listOf("a", "b", "c"),
            isCancelled = { false },
            delete = { ArchiveMutation.Done(it == "a") },
            deleteFailed = { created++; if (created == 1) firstError else IllegalStateException("later") },
        )
        assertTrue(outcome.deletedAny)
        assertSame(firstError, outcome.failure)
        assertEquals(1, created)
    }

    @Test fun `a thrown delete is the failure and later archives are still attempted`() = runBlocking {
        val boom = RuntimeException("boom")
        val attempted = mutableListOf<String>()
        val outcome = deleteEntryArchives(
            archives = listOf("a", "b"),
            isCancelled = { false },
            delete = { attempted += it; if (it == "a") throw boom else ArchiveMutation.Done(true) },
            deleteFailed = { IllegalStateException("unused") },
        )
        assertEquals(listOf("a", "b"), attempted)
        assertSame(boom, outcome.failure)
    }

    /** 验收：AS-41.1。锁定与否只看删除入口在锁内读到的磁盘结果。 */
    @Test fun `archives locked on disk are skipped and an all locked entry is neither success nor failure`() = runBlocking {
        val outcome = deleteEntryArchives(
            archives = listOf("a", "b"),
            isCancelled = { false },
            delete = { ArchiveMutation.Locked },
            deleteFailed = { IllegalStateException("unused") },
        )
        assertEquals(2, outcome.skippedLocked)
        assertFalse(outcome.deletedAny)
        assertNull(outcome.failure)
    }

    @Test fun `busy is a failure, not a locked skip`() = runBlocking {
        val outcome = deleteEntryArchives(
            archives = listOf("a"),
            isCancelled = { false },
            delete = { ArchiveMutation.Busy },
            deleteFailed = { IllegalStateException("busy") },
        )
        assertEquals(0, outcome.skippedLocked)
        assertEquals("busy", outcome.failure?.message)
    }
}
