package tiiehenry.android.app.snapshot.main.launch.batch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 验收：AS-25.7。 */
class BatchArchiveOutcomeTest {

    @Test fun `force cancel on the only app is stopped, with that app unfinished`() {
        val outcome = batchArchiveOutcome(total = 1, succeeded = 0, failed = 0, stoppedEarly = false, cancelRequested = true)
        assertTrue(outcome.cancelled)
        assertEquals(0, outcome.finished)
        assertEquals(1, outcome.unfinished)
    }

    @Test fun `cancel between apps counts done and not started`() {
        val outcome = batchArchiveOutcome(total = 5, succeeded = 2, failed = 1, stoppedEarly = true, cancelRequested = true)
        assertTrue(outcome.cancelled)
        assertEquals(3, outcome.finished)
        assertEquals(2, outcome.unfinished)
    }

    @Test fun `a run nobody cancelled is finished even with failures`() {
        val outcome = batchArchiveOutcome(total = 3, succeeded = 2, failed = 1, stoppedEarly = false, cancelRequested = false)
        assertFalse(outcome.cancelled)
        assertEquals(0, outcome.unfinished)
    }

    @Test fun `a scope cancelled without a user cancel still reads as stopped`() {
        val outcome = batchArchiveOutcome(total = 3, succeeded = 1, failed = 0, stoppedEarly = true, cancelRequested = false)
        assertTrue(outcome.cancelled)
        assertEquals(2, outcome.unfinished)
    }

    @Test fun `the batch dialog and toast say stopped once cancel was requested`() {
        val text = source("main/launch/GroupBatchArchiver.kt")
        val finish = text.substringAfter("private fun finishBatch(").substringBefore("private fun calculateArchiveSize")
        assertTrue(text.contains("val outcome = batchArchiveOutcome("))
        assertTrue(finish.contains("outcome.cancelled"))
        assertTrue(finish.contains("R.string.group_batch_archive_stopped_summary"))
        assertTrue(finish.contains("stoppedSummary ?: context.getString(R.string.group_batch_archive_complete)"))
        val label = text.substringAfter("private fun updateDialogFinishState(").substringBefore("private fun showSuccessAppsDialog")
        assertTrue(label.contains("if (isCancelled) R.string.timeline_batch_cancelled else R.string.timeline_batch_finished"))
    }

    private fun source(relative: String): String {
        val path = "src/main/java/tiiehenry/android/app/snapshot/$relative"
        var dir = File(System.getProperty("user.dir")).absoluteFile
        repeat(8) {
            File(dir, path).takeIf { it.isFile }?.let { return it.readText() }
            File(dir, "app/$path").takeIf { it.isFile }?.let { return it.readText() }
            dir = dir.parentFile ?: return@repeat
        }
        error("source not found: $relative")
    }
}
