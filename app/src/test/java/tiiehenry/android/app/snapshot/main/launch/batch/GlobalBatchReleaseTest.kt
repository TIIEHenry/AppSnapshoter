package tiiehenry.android.app.snapshot.main.launch.batch

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.app.snapshot.group.PackageOpGuard
import tiiehenry.android.app.snapshot.main.launch.makearchive.launchWithFinish
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** 验收：AS-05.2。 */
class GlobalBatchReleaseTest {

    private val mainExecutor = Executors.newSingleThreadExecutor { Thread(it, "fake-main") }
    private val main: ExecutorCoroutineDispatcher = mainExecutor.asCoroutineDispatcher()
    private val dir = "/sdcard/Snapshot/group/com.example"

    @After
    fun tearDown() {
        main.close()
    }

    private fun uiScope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun threadName(): String = Thread.currentThread().name.substringBefore(" @")

    @Test
    fun `cancelled batch scope releases the global lock and still runs the ui tail on main`() = runBlocking {
        val guard = PackageOpGuard()
        assertTrue(guard.tryBeginGlobalBatch())
        val scope = uiScope()
        val entered = CompletableDeferred<Unit>()
        val events = Collections.synchronizedList(mutableListOf<String>())
        val job = launchGlobalBatch(
            scope,
            Dispatchers.Default,
            endBatch = guard::endGlobalBatch,
            onFinished = {
                events += "ui:${threadName()}:batch=${guard.isGlobalBatchRunning()}"
            },
            mainDispatcher = main,
        ) {
            entered.complete(Unit)
            awaitCancellation()
        }
        entered.await()
        scope.cancel()
        job.join()

        assertFalse(guard.isGlobalBatchRunning())
        assertEquals(listOf("ui:fake-main:batch=false"), events)
        assertTrue(guard.tryBeginPackageOp(dir))
        guard.endPackageOp(dir)
    }

    @Test
    fun `failing batch body releases the global lock`() = runBlocking {
        val guard = PackageOpGuard()
        assertTrue(guard.tryBeginGlobalBatch())
        val finished = AtomicInteger()
        val failure = CompletableDeferred<Throwable>()
        val scope = CoroutineScope(
            SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> failure.complete(e) },
        )
        val job = launchGlobalBatch(scope, Dispatchers.Default, guard::endGlobalBatch, { finished.incrementAndGet() }, main) {
            error("boom")
        }
        job.join()
        assertEquals("boom", failure.await().message)
        assertFalse(guard.isGlobalBatchRunning())
        assertEquals(1, finished.get())
    }

    @Test
    fun `batch launched into an already cancelled scope skips the body and still releases the global lock`() = runBlocking {
        val guard = PackageOpGuard()
        assertTrue(guard.tryBeginGlobalBatch())
        val scope = uiScope()
        scope.cancel()
        val bodyRan = AtomicBoolean(false)
        val finishedOn = Collections.synchronizedList(mutableListOf<String>())
        val job = launchGlobalBatch(
            scope,
            Dispatchers.Default,
            endBatch = guard::endGlobalBatch,
            onFinished = { finishedOn += "${threadName()}:batch=${guard.isGlobalBatchRunning()}" },
            mainDispatcher = main,
        ) {
            bodyRan.set(true)
        }
        job.join()

        assertFalse(bodyRan.get())
        assertFalse(guard.isGlobalBatchRunning())
        assertEquals(listOf("fake-main:batch=false"), finishedOn)
        guard.assertIdleAfterBatch()
    }

    private fun PackageOpGuard.assertIdleAfterBatch() {
        assertFalse(isBusy())
        assertTrue(tryBeginPackageOp(dir))
        endPackageOp(dir)
    }

    @Test
    fun `archiver item lock is released when the scope was cancelled before the snapshot started`() = runBlocking {
        val guard = PackageOpGuard()
        assertTrue(guard.tryBeginGlobalBatch())
        assertTrue(guard.tryBeginPackageOpWhileBatch(dir))
        val scope = uiScope()
        scope.cancel()
        val bodyRan = AtomicBoolean(false)
        val finished = AtomicInteger()
        val job = launchWithFinish(scope, Dispatchers.Default, main, onFinish = {
            guard.endPackageOp(dir)
            finished.incrementAndGet()
        }) {
            bodyRan.set(true)
        }
        job.join()

        assertFalse(bodyRan.get())
        assertEquals(1, finished.get())
        guard.endGlobalBatch()
        assertFalse(guard.isBusy(dir))
        assertTrue(guard.tryBeginPackageOp(dir))
        guard.endPackageOp(dir)
    }

    @Test
    fun `archiver item lock is released when the scope is cancelled mid snapshot`() = runBlocking {
        val guard = PackageOpGuard()
        assertTrue(guard.tryBeginGlobalBatch())
        assertTrue(guard.tryBeginPackageOpWhileBatch(dir))
        val scope = uiScope()
        val entered = CompletableDeferred<Unit>()
        val finishedOn = Collections.synchronizedList(mutableListOf<String>())
        val job = launchWithFinish(scope, Dispatchers.Default, main, onFinish = {
            guard.endPackageOp(dir)
            finishedOn += threadName()
        }) {
            entered.complete(Unit)
            awaitCancellation()
        }
        entered.await()
        scope.cancel()
        job.join()

        assertEquals(listOf("fake-main"), finishedOn)
        guard.endGlobalBatch()
        assertFalse(guard.isBusy())
    }

    @Test
    fun `launchWithFinish delivers onFinish once after a normal run`() = runBlocking {
        val events = Collections.synchronizedList(mutableListOf<String>())
        val job = launchWithFinish(uiScope(), Dispatchers.Default, main, onFinish = { events += "finish" }) {
            events += "body"
        }
        job.join()
        assertEquals(listOf("body", "finish"), events)
    }
}
