package tiiehenry.android.app.snapshot.repository

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 架构审查 r04-3：`isAppsLoading` 只由 [LoadingCounter] 写，入口经 `track` 进出。
 * 前置步骤抛错、协程取消、两次拉取排队时，加载态都按计数收尾，不会卡在 true，也不会在排队期间被提前写成 false。
 * 验收：AS-32.1。
 */
class LoadingCounterTest {

    private val published = mutableListOf<Boolean>()
    private val counter = LoadingCounter { published += it }

    @Test fun `failing precondition still clears loading`() {
        assertThrows(IllegalStateException::class.java) {
            counter.track { throw IllegalStateException("providers unavailable") }
        }
        assertFalse(counter.isLoading)
        assertEquals(listOf(true, false), published)
    }

    @Test fun `nested entries publish once per edge`() {
        counter.track {
            counter.track { assertTrue(counter.isLoading) }
            assertTrue(counter.isLoading)
        }
        assertEquals(listOf(true, false), published)
    }

    @Test fun `queued load keeps loading true until the last one leaves`() = runBlocking {
        val mutex = Mutex()
        val firstHolding = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val first = launch(Dispatchers.Default) {
            counter.track {
                mutex.withLock {
                    firstHolding.complete(Unit)
                    releaseFirst.await()
                }
            }
        }
        firstHolding.await()
        val queuedEntered = CompletableDeferred<Unit>()
        val releaseQueued = CompletableDeferred<Unit>()
        val queued = launch(Dispatchers.Default) {
            counter.track {
                queuedEntered.complete(Unit)
                mutex.withLock { releaseQueued.await() }
            }
        }
        queuedEntered.await()
        releaseFirst.complete(Unit)
        first.join()
        assertTrue(counter.isLoading)
        assertEquals(listOf(true), published)
        releaseQueued.complete(Unit)
        queued.join()
        assertFalse(counter.isLoading)
        assertEquals(listOf(true, false), published)
    }

    @Test fun `cancelled entry clears loading`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.Default) {
            counter.track {
                entered.complete(Unit)
                CompletableDeferred<Unit>().await()
            }
        }
        entered.await()
        assertTrue(counter.isLoading)
        job.cancelAndJoin()
        assertFalse(counter.isLoading)
        assertEquals(listOf(true, false), published)
    }

    @Test fun `exit without enter is rejected`() {
        assertThrows(IllegalStateException::class.java) { counter.exit() }
        assertTrue(published.isEmpty())
    }

    @Test fun `repository writes isAppsLoading only through the counter`() {
        val text = repositorySource()
        val writes = Regex("""isAppsLoading\.(postValue|setValue|value\s*=)""").findAll(text).toList()
        assertEquals(1, writes.size)
        assertTrue(
            "the only write must be the LoadingCounter publisher",
            Regex("""LoadingCounter\s*\{\s*isAppsLoading\.postValue\(it\)\s*}""").containsMatchIn(text),
        )
    }

    private fun repositorySource(): String {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val file = File(dir, "app/src/main/java/tiiehenry/android/app/snapshot/repository/AppDataRepository.kt")
            if (file.isFile) return file.readText()
            dir = dir.parentFile
        }
        error("AppDataRepository.kt not found")
    }
}
