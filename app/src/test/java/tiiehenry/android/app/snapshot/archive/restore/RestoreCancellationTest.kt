package tiiehenry.android.app.snapshot.archive.restore

import android.os.IBinder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.app.snapshot.archive.make.TaskSession
import tiiehenry.android.snapshot.fs.CompressErrorCode
import tiiehenry.android.snapshot.task.ITaskHandler
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.coroutines.coroutineContext

/**
 * 验收：AS-07.1、AS-07.2、AS-07.3。用假的目标目录和解压任务驱动 [rewriteFromStart]、[runRestoreSteps]
 * 与 [completeRestore]，组合方式与 `ArchiveRestorer.restoreArchive` 相同。
 */
class RestoreCancellationTest {

    /** 一次恢复的目标：每项替换后内容从 old 变 new。 */
    private class FakeTarget(items: List<String>) {
        val content = items.associateWith { "old" }.toMutableMap()
        val events = mutableListOf<String>()
        var recordWritten = false
        var sideRestored = false
    }

    /** 像解压器一样阻塞在 `start()`，被 `cancel()` 后不发布结果。 */
    private class BlockingTask : ITaskHandler {
        val started = CountDownLatch(1)
        private val cancelled = CountDownLatch(1)
        @Volatile var published = false
        override fun id() = "fake"
        override fun start(): Int {
            started.countDown()
            if (cancelled.await(5, TimeUnit.SECONDS)) return CompressErrorCode.ERR_CANCELLED
            published = true
            return CompressErrorCode.OK
        }
        override fun cancel() = cancelled.countDown()
        override fun asBinder(): IBinder? = null
    }

    private val items = listOf("data", "user", "user_de")

    private suspend fun restore(
        target: FakeTarget,
        session: TaskSession,
        replace: suspend (String) -> Unit = { name -> target.content[name] = "new" },
    ) {
        rewriteFromStart(session, cancelledMessage = { "cancelled" }) {
            target.events += "forceStop"
            runRestoreSteps(
                items.map { name -> RestoreStep(name) { replace(name); target.events += name } },
                session,
                onStep = { _, _ -> withContext(Dispatchers.Default) { delay(5) } },
                partial = { replaced, notReplaced -> PartialRestoreException("partial", replaced, notReplaced) },
            )
            completeRestore(true, writeRecord = { target.recordWritten = true }) {
                target.sideRestored = true
                emptyList()
            }
        }
    }

    @Test fun `cancel before the rewrite start changes nothing`() = runBlocking {
        val target = FakeTarget(items)
        val session = TaskSession().apply { cancel() }
        val thrown = runCatching { restore(target, session) }.exceptionOrNull()
        assertTrue(thrown is RestoreCancelledException)
        assertTrue(target.events.isEmpty())
        assertTrue(target.content.values.all { it == "old" })
        assertFalse(target.recordWritten)
        assertFalse(target.sideRestored)
    }

    @Test fun `coroutine cancellation before the rewrite start changes nothing`() = runBlocking {
        val target = FakeTarget(items)
        val job = launch {
            coroutineContext.cancel()
            restore(target, TaskSession())
        }
        job.join()
        assertTrue(job.isCancelled)
        assertTrue(target.events.isEmpty())
        assertFalse(target.recordWritten)
    }

    @Test fun `coroutine cancellation after the rewrite start does not interrupt the restore`() = runBlocking {
        val target = FakeTarget(items)
        val job = launch(Dispatchers.Default) {
            val caller = coroutineContext.job
            restore(target, TaskSession()) { name ->
                if (name == "data") caller.cancel()
                target.content[name] = "new"
            }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(listOf("forceStop") + items, target.events)
        assertTrue(target.content.values.all { it == "new" })
        assertTrue(target.recordWritten)
        assertTrue(target.sideRestored)
    }

    @Test fun `force cancel before the second item reports a partial restore without a record`() = runBlocking {
        val target = FakeTarget(items)
        val session = TaskSession()
        val thrown = runCatching {
            restore(target, session) { name ->
                target.content[name] = "new"
                if (name == "data") session.cancel(force = true)
            }
        }.exceptionOrNull()
        assertTrue(thrown is PartialRestoreException)
        thrown as PartialRestoreException
        assertEquals(listOf("data"), thrown.replaced)
        assertEquals(listOf("user", "user_de"), thrown.notReplaced)
        assertEquals(mapOf("data" to "new", "user" to "old", "user_de" to "old"), target.content)
        assertFalse(target.recordWritten)
        assertFalse(target.sideRestored)
    }

    @Test fun `force cancel interrupts the running item and leaves its target unchanged`() = runBlocking {
        val target = FakeTarget(items)
        val session = TaskSession()
        val task = BlockingTask()
        val canceller = thread {
            task.started.await(5, TimeUnit.SECONDS)
            session.cancel(force = true)
        }
        val thrown = withTimeout(3_000) {
            runCatching {
                restore(target, session) { name ->
                    if (name == "user") {
                        withContext(Dispatchers.IO) { session.startAttached(task) }
                        if (!task.published) throw IllegalStateException("Decompression cancelled")
                    }
                    target.content[name] = "new"
                }
            }.exceptionOrNull()
        }
        canceller.join()
        assertTrue(thrown is PartialRestoreException)
        thrown as PartialRestoreException
        assertFalse(task.published)
        assertEquals(listOf("data"), thrown.replaced)
        assertEquals(listOf("user", "user_de"), thrown.notReplaced)
        assertEquals("old", target.content["user"])
        assertFalse(target.recordWritten)
    }

    @Test fun `normal cancel does not interrupt the current app`() = runBlocking {
        val target = FakeTarget(items)
        val session = TaskSession()
        restore(target, session) { name ->
            if (name == "data") session.cancel()
            target.content[name] = "new"
        }
        assertTrue(session.isCancelled)
        assertTrue(target.content.values.all { it == "new" })
        assertTrue(target.recordWritten)
        assertTrue(target.sideRestored)
    }

    @Test fun `ordinary failure without force cancel propagates unchanged`() = runBlocking {
        val failure = IllegalStateException("tar failed")
        val thrown = runCatching {
            runRestoreSteps(
                listOf(RestoreStep("data") { throw failure }),
                TaskSession(),
                onStep = { _, _ -> },
                partial = { r, n -> PartialRestoreException("partial", r, n) },
            )
        }.exceptionOrNull()
        assertTrue(thrown === failure)
    }

    @Test fun `partial restore is an ordinary failure that shows only the user text`() {
        val partial: Exception = PartialRestoreException("已强制取消", listOf("data"), emptyList())
        assertFalse(partial is CancellationException)
        assertEquals("已强制取消", partial.toString())
    }

    @Test fun `waits for the rewrite to finish even when the caller is cancelled mid item`() = runBlocking {
        val target = FakeTarget(items)
        val inItem = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.Default) {
            restore(target, TaskSession()) { name ->
                if (name == "user") {
                    inItem.complete(Unit)
                    release.await()
                }
                target.content[name] = "new"
            }
        }
        inItem.await()
        job.cancel()
        release.complete(Unit)
        job.join()
        assertTrue(target.content.values.all { it == "new" })
        assertTrue(target.recordWritten)
    }
}
