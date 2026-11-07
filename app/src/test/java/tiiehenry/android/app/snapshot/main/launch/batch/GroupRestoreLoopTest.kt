package tiiehenry.android.app.snapshot.main.launch.batch

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.app.snapshot.archive.make.TaskSession
import tiiehenry.android.app.snapshot.archive.restore.PartialRestoreException
import tiiehenry.android.app.snapshot.archive.restore.rewriteFromStart
import kotlin.coroutines.coroutineContext

/** 验收：AS-07.2、AS-07.3、AS-07.4（分组批量与时间线批量共用 [runGroupRestoreLoop]）。 */
class GroupRestoreLoopTest {
    private class Outcome {
        val started = mutableListOf<String>()
        val succeeded = mutableListOf<String>()
        val failed = mutableMapOf<String, Exception>()
        val stale = mutableListOf<Int>()
    }

    private suspend fun run(
        apps: List<String?>,
        session: TaskSession = TaskSession(),
        outcome: Outcome = Outcome(),
        restore: suspend (String, TaskSession) -> Unit,
    ): Outcome {
        runGroupRestoreLoop(
            taskCount = apps.size,
            session = session,
            resolve = { apps[it] },
            onItem = { _, app -> outcome.started += app },
            onStale = { outcome.stale += it },
            restore = restore,
            onSucceeded = { _, app -> outcome.succeeded += app },
            onFailed = { index, e -> outcome.failed[apps[index] ?: "#$index"] = e },
        )
        return outcome
    }

    /** 与 `ArchiveRestorer` 同样的组合：起点检查后整段不可取消。 */
    private suspend fun fakeRestore(session: TaskSession, body: suspend () -> Unit) =
        rewriteFromStart(session, cancelledMessage = { "cancelled" }) { body() }

    @Test fun `partial restore goes to the failed list and stops the batch`() = runBlocking {
        val session = TaskSession()
        val out = run(listOf("a", "b", "c"), session) { app, s ->
            fakeRestore(s) {
                if (app == "b") {
                    s.cancel(force = true)
                    throw PartialRestoreException("partial", listOf("apk"), listOf("data"))
                }
            }
        }
        assertEquals(listOf("a", "b"), out.started)
        assertEquals(listOf("a"), out.succeeded)
        assertTrue(out.failed["b"] is PartialRestoreException)
        assertEquals(setOf("b"), out.failed.keys)
    }

    @Test fun `cancel before the rewrite start counts in neither list`() = runBlocking {
        val session = TaskSession()
        val out = run(listOf("a", "b"), session) { _, s ->
            s.cancel()
            fakeRestore(s) { error("must not rewrite") }
        }
        assertEquals(listOf("a"), out.started)
        assertTrue(out.succeeded.isEmpty())
        assertTrue(out.failed.isEmpty())
    }

    @Test fun `normal cancel finishes the current app and does not start the next`() = runBlocking {
        val session = TaskSession()
        val out = run(listOf("a", "b"), session) { _, s ->
            fakeRestore(s) { s.cancel() }
        }
        assertEquals(listOf("a"), out.started)
        assertEquals(listOf("a"), out.succeeded)
        assertTrue(out.failed.isEmpty())
    }

    @Test fun `scope cancellation finishes the current app and stops before the next`() = runBlocking {
        val out = Outcome()
        val job = launch(Dispatchers.Default) {
            val batch = coroutineContext.job
            run(listOf("a", "b"), outcome = out) { _, s ->
                fakeRestore(s) { batch.cancel() }
            }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(listOf("a"), out.started)
        assertEquals(listOf("a"), out.succeeded)
    }

    @Test fun `ordinary failures and stale entries do not stop the batch`() = runBlocking {
        val out = run(listOf("a", null, "c")) { app, _ ->
            if (app == "a") throw IllegalStateException("boom")
        }
        assertEquals(listOf("a", "c"), out.started)
        assertEquals(listOf(1), out.stale)
        assertEquals(listOf("c"), out.succeeded)
        assertEquals(setOf("a"), out.failed.keys)
    }

    @Test fun `a resolve failure is recorded and the batch continues`() = runBlocking {
        val out = Outcome()
        runGroupRestoreLoop(
            taskCount = 2,
            session = TaskSession(),
            resolve = { if (it == 0) throw IllegalStateException("gone") else "b" },
            onItem = { _, app -> out.started += app },
            onStale = { out.stale += it },
            restore = { _, _ -> },
            onSucceeded = { _, app -> out.succeeded += app },
            onFailed = { index, e -> out.failed["#$index"] = e },
        )
        assertEquals(setOf("#0"), out.failed.keys)
        assertEquals(listOf("b"), out.succeeded)
    }

    @Test fun `coroutine cancellation from restore is not swallowed`() = runBlocking {
        val thrown = runCatching {
            run(listOf("a")) { _, _ -> throw CancellationException("scope gone") }
        }.exceptionOrNull()
        assertTrue(thrown is CancellationException)
    }
}
