package tiiehenry.android.app.snapshot.main.timeline

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

/** 验收：AS-24.1。 */
class LatestQueryRunnerTest {

    @Test fun `older query finishing last does not overwrite the newer result`() = runBlocking {
        val parent = coroutineContext.job
        val runner = LatestQueryRunner<String>(this, Dispatchers.Default)
        val results = mutableListOf<String>()
        val oldStarted = CompletableDeferred<Unit>()
        val releaseOld = CompletableDeferred<Unit>()
        val newDelivered = CompletableDeferred<Unit>()

        runner.run(query = {
            oldStarted.complete(Unit)
            withContext(NonCancellable) { releaseOld.await() }
            "old"
        }) { results += it }
        withTimeout(5_000) { oldStarted.await() }

        runner.run(query = { "new" }) {
            results += it
            newDelivered.complete(Unit)
        }
        withTimeout(5_000) { newDelivered.await() }
        releaseOld.complete(Unit)
        joinChildren(parent)

        assertEquals(listOf("new"), results)
    }

    @Test fun `sequential queries each deliver`() = runBlocking {
        val parent = coroutineContext.job
        val runner = LatestQueryRunner<Int>(this, Dispatchers.Default)
        val results = mutableListOf<Int>()
        runner.run(query = { 1 }) { results += it }
        joinChildren(parent)
        runner.run(query = { 2 }) { results += it }
        joinChildren(parent)

        assertEquals(listOf(1, 2), results)
    }

    /** 不能包在 withTimeout 里：那会把自己算进 children。 */
    private suspend fun joinChildren(parent: Job) {
        parent.children.forEach { it.join() }
    }
}
