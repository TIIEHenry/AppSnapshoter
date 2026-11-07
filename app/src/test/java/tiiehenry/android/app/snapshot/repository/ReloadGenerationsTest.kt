package tiiehenry.android.app.snapshot.repository

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** r04-4：写操作之后的刷新一定触发一轮在写入之后读盘的重载。 */
class ReloadGenerationsTest {

    private val lock = Mutex()
    private val generations = ReloadGenerations()
    private var disk = 0
    private var loaded = -1
    private var reloads = 0

    private suspend fun reload(gate: CompletableDeferred<Unit>? = null, fail: Boolean = false) {
        val generation = generations.begin()
        reloads++
        val read = disk
        gate?.await()
        if (fail) throw IllegalStateException("reload failed")
        loaded = read
        generations.complete(generation)
    }

    private suspend fun request(
        gate: CompletableDeferred<Unit>? = null,
        fail: Boolean = false,
    ): Int = reloadCoalesced(lock, generations, reload = { reload(gate, fail) }, current = { loaded })

    @Test
    fun refreshAfterWriteDoesNotReuseReloadAlreadyRunning() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val first = async { request(gate) }
        yield()
        assertEquals(1, reloads)

        disk = 1
        val refresh = async { request() }
        yield()
        gate.complete(Unit)

        assertEquals(0, first.await())
        assertEquals(1, refresh.await())
        assertEquals(2, reloads)
    }

    @Test
    fun requestsWaitingBeforeReloadStartsShareIt() = runBlocking {
        lock.lock()
        val a = async { request() }
        val b = async { request() }
        yield()
        disk = 7
        lock.unlock()

        assertEquals(7, a.await())
        assertEquals(7, b.await())
        assertEquals(1, reloads)
    }

    @Test
    fun failedReloadAnswersNoRequest() = runBlocking {
        lock.lock()
        val failing = async { runCatching { request(fail = true) } }
        val waiting = async { request() }
        yield()
        disk = 3
        lock.unlock()

        assertTrue(failing.await().isFailure)
        assertEquals(3, waiting.await())
        assertEquals(2, reloads)
    }

    @Test
    fun sequentialRequestsEachReload() = runBlocking {
        request()
        disk = 5
        launch { request() }.join()
        assertEquals(5, loaded)
        assertEquals(2, reloads)
    }
}
