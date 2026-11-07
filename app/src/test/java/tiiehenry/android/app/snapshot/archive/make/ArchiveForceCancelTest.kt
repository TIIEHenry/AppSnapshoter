package tiiehenry.android.app.snapshot.archive.make

import android.os.IBinder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.app.snapshot.archive.MemoryArchiveFs
import tiiehenry.android.snapshot.fs.CompressErrorCode
import tiiehenry.android.snapshot.task.ITaskHandler
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 验收：AS-25.1（发布之前任何阶段的强制取消都按未创建处理）、I1 的 app 一侧。 */
class ArchiveForceCancelTest {
    /** Blocks like a compressor until cancelled. */
    private class BlockingCompress : ITaskHandler {
        val started = CountDownLatch(1)
        private val cancelled = CountDownLatch(1)
        override fun id() = "data"
        override fun start(): Int {
            started.countDown()
            return if (cancelled.await(5, TimeUnit.SECONDS)) CompressErrorCode.ERR_CANCELLED else CompressErrorCode.OK
        }
        override fun cancel() = cancelled.countDown()
        override fun asBinder(): IBinder? = null
    }

    private class CountingTask(private val code: Int = CompressErrorCode.OK) : ITaskHandler {
        var starts = 0
        override fun id() = "meta-info"
        override fun start(): Int = code.also { starts++ }
        override fun cancel() {}
        override fun asBinder(): IBinder? = null
    }

    private val pending = "/g/pkg/.snapshot-1.pending"
    private val final = "/g/pkg/20261107_120000_000"

    @Test(timeout = 10_000)
    fun `force cancel interrupts the running payload task and publishes nothing`() {
        val fs = MemoryArchiveFs().apply { mkdirs(pending) }
        val payload = BlockingCompress()
        val meta = CountingTask()
        val session = TaskSession()
        val committer = SnapshotCommitter(
            fs, "/g/pkg",
            isCancelled = { session.isForceCancelled },
            startTask = session::startAttached,
        )
        val tasks = SnapshotTasks(pending, linkedMapOf<String, ITaskHandler>("data" to payload), final, meta = meta)
        val pool = Executors.newSingleThreadExecutor()
        try {
            val outcome = pool.submit<SnapshotCommitOutcome> { runBlocking { committer.commit(tasks) } }
            assertTrue(payload.started.await(2, TimeUnit.SECONDS))
            val cancelledAt = System.nanoTime()
            session.cancel(force = true)
            assertEquals(SnapshotCommitOutcome.Cancelled, outcome.get(2, TimeUnit.SECONDS))
            assertTrue(System.nanoTime() - cancelledAt < TimeUnit.SECONDS.toNanos(2))
        } finally {
            pool.shutdownNow()
        }
        assertEquals(0, meta.starts)
        assertFalse(fs.exists(pending))
        assertFalse(fs.exists(final))
    }

    @Test fun `force cancel while the manifest is written ends as not created, like one during compression`() {
        val fs = MemoryArchiveFs().apply { mkdirs(pending) }
        val session = TaskSession()
        val meta = object : ITaskHandler {
            override fun id() = "meta-info"
            override fun start(): Int {
                session.cancel(force = true)
                return CompressErrorCode.OK
            }
            override fun cancel() {}
            override fun asBinder(): IBinder? = null
        }
        val committer = SnapshotCommitter(
            fs, "/g/pkg",
            isCancelled = { session.isForceCancelled },
            startTask = session::startAttached,
        )
        val tasks = SnapshotTasks(pending, linkedMapOf<String, ITaskHandler>("data" to CountingTask()), final, meta = meta)
        assertEquals(SnapshotCommitOutcome.Cancelled, runBlocking { committer.commit(tasks, runUninstall = true) })
        assertFalse(fs.exists(pending))
        assertFalse(fs.exists(final))
    }

    @Test fun `a task cancelled without a force cancel is a payload failure`() {
        val fs = MemoryArchiveFs().apply { mkdirs(pending) }
        val committer = SnapshotCommitter(fs, "/g/pkg", isCancelled = { false })
        val tasks = SnapshotTasks(
            pending, linkedMapOf<String, ITaskHandler>("data" to CountingTask(CompressErrorCode.ERR_CANCELLED)),
            final, meta = CountingTask(),
        )
        val failure = runCatching { runBlocking { committer.commit(tasks) } }.exceptionOrNull() as SnapshotCommitException
        assertEquals(SnapshotCommitStage.PAYLOAD, failure.stage)
        assertEquals(CompressErrorCode.ERR_CANCELLED, failure.taskCode)
        assertFalse(fs.exists(pending))
    }

    @Test fun `a failed payload task reports its code`() {
        val fs = MemoryArchiveFs().apply { mkdirs(pending) }
        val committer = SnapshotCommitter(fs, "/g/pkg")
        val tasks = SnapshotTasks(
            pending, linkedMapOf<String, ITaskHandler>("data" to CountingTask(CompressErrorCode.ERR_TAR_FAILED)),
            final, meta = CountingTask(),
        )
        val failure = runCatching { runBlocking { committer.commit(tasks) } }.exceptionOrNull() as SnapshotCommitException
        assertEquals("data", failure.taskName)
        assertEquals(CompressErrorCode.ERR_TAR_FAILED, failure.taskCode)
    }

    @Test fun `local task runs once and maps its failures`() {
        var runs = 0
        val ok = LocalTaskRun { runs++; true }
        assertEquals(CompressErrorCode.OK, ok.start())
        assertEquals(CompressErrorCode.ERR_ALREADY_STARTED, ok.start())
        assertEquals(1, runs)
        assertEquals(CompressErrorCode.ERR_FAILED, LocalTaskRun { false }.start())
        val errors = mutableListOf<Exception>()
        assertEquals(CompressErrorCode.ERR_IO, LocalTaskRun(onError = { errors += it }) { error("write failed") }.start())
        assertEquals(1, errors.size)
    }

    @Test fun `local task cancelled before it starts does not run`() {
        var ran = false
        val run = LocalTaskRun { ran = true; true }
        run.cancel()
        assertEquals(CompressErrorCode.ERR_CANCELLED, run.start())
        assertFalse(ran)
    }
}
