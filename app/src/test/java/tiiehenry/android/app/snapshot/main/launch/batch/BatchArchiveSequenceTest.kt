package tiiehenry.android.app.snapshot.main.launch.batch

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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

/** 验收：AS-05.2。经过 `GroupBatchArchiver` 实际使用的推进链与 `launchWithFinish`。 */
class BatchArchiveSequenceTest {

    private val mainExecutor = Executors.newSingleThreadExecutor { Thread(it, "fake-main") }
    private val main: ExecutorCoroutineDispatcher = mainExecutor.asCoroutineDispatcher()
    private val apps = listOf("com.a", "com.b", "com.c")

    @After
    fun tearDown() {
        main.close()
    }

    private fun dirOf(pkg: String) = "/sdcard/Snapshot/group/$pkg"
    private fun keyOf(pkg: String) = ItemPackageOp(dirOf(pkg), "0:$pkg")

    private class Run {
        val events: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val done = CompletableDeferred<Boolean>()
    }

    /** 与 GroupBatchArchiver 相同的接线：每项一个 launchWithFinish，onFinish 交回推进链。 */
    private fun start(
        guard: PackageOpGuard,
        scope: CoroutineScope,
        cancelled: AtomicBoolean = AtomicBoolean(false),
        body: suspend (String, Run) -> Unit = { _, _ -> },
        onFinishTwice: Boolean = false,
        checkScope: Boolean = true,
    ): Run {
        val run = Run()
        archiveSequentially(
            items = apps,
            guard = guard,
            packageOp = ::keyOf,
            isCancelled = { cancelled.get() || (checkScope && !scope.isActive) },
            onItem = { _, pkg -> run.events += "item:$pkg" },
            onBusy = { pkg -> run.events += "busy:$pkg" },
            startSnapshot = { pkg, onFinish ->
                launchWithFinish(scope, Dispatchers.Default, main, onFinish = {
                    onFinish()
                    if (onFinishTwice) onFinish()
                }) {
                    run.events += "body:$pkg:${guard.isBusy(dirOf(pkg))}"
                    body(pkg, run)
                }
            },
            endBatch = guard::endGlobalBatch,
            onFinished = { wasCancelled ->
                run.events += "finished:$wasCancelled:batch=${guard.isGlobalBatchRunning()}"
                if (!run.done.complete(wasCancelled)) error("onFinished twice")
            },
        )
        return run
    }

    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun PackageOpGuard.assertIdle() {
        assertFalse(isGlobalBatchRunning())
        assertFalse(isBusy())
        apps.forEach { assertFalse(isAppBusy("0:$it")) }
        assertTrue(tryBeginGlobalBatch())
        endGlobalBatch()
    }

    private fun Run.await(): Boolean = runBlocking { withTimeout(5_000) { done.await() } }

    @Test
    fun `every item runs under its own lock and the batch ends once`() {
        val guard = PackageOpGuard()
        assertTrue(guard.tryBeginGlobalBatch())
        val run = start(guard, scope())
        assertFalse(run.await())
        Thread.sleep(50)
        assertEquals(
            listOf(
                "item:com.a", "body:com.a:true",
                "item:com.b", "body:com.b:true",
                "item:com.c", "body:com.c:true",
                "finished:false:batch=false",
            ),
            run.events.toList(),
        )
        guard.assertIdle()
    }

    @Test
    fun `scope cancelled before the first snapshot releases every lock and reports cancelled`() {
        val guard = PackageOpGuard()
        assertTrue(guard.tryBeginGlobalBatch())
        val scope = scope()
        scope.cancel()
        val run = start(guard, scope)
        assertTrue(run.await())
        Thread.sleep(50)
        assertEquals(listOf("finished:true:batch=false"), run.events.toList())
        guard.assertIdle()
    }

    @Test
    fun `snapshots launched into a cancelled scope skip their body but still release each lock`() {
        val guard = PackageOpGuard()
        assertTrue(guard.tryBeginGlobalBatch())
        val scope = scope()
        scope.cancel()
        val run = start(guard, scope, checkScope = false)
        assertFalse(run.await())
        Thread.sleep(50)
        assertEquals(
            listOf("item:com.a", "item:com.b", "item:com.c", "finished:false:batch=false"),
            run.events.toList(),
        )
        guard.assertIdle()
    }

    @Test
    fun `scope cancelled mid snapshot releases the item lock and stops the batch once`() {
        val guard = PackageOpGuard()
        assertTrue(guard.tryBeginGlobalBatch())
        val scope = scope()
        val entered = CompletableDeferred<Unit>()
        val run = start(guard, scope, body = { pkg, _ ->
            if (pkg == "com.b") {
                entered.complete(Unit)
                awaitCancellation()
            }
        })
        runBlocking { withTimeout(5_000) { entered.await() } }
        scope.cancel()
        assertTrue(run.await())
        Thread.sleep(50)
        assertEquals(
            listOf("item:com.a", "body:com.a:true", "item:com.b", "body:com.b:true", "finished:true:batch=false"),
            run.events.toList(),
        )
        guard.assertIdle()
    }

    @Test
    fun `stop request is honoured after the running item finishes`() {
        val guard = PackageOpGuard()
        assertTrue(guard.tryBeginGlobalBatch())
        val cancelled = AtomicBoolean(false)
        val run = start(guard, scope(), cancelled, body = { pkg, _ -> if (pkg == "com.a") cancelled.set(true) })
        assertTrue(run.await())
        Thread.sleep(50)
        assertEquals(listOf("item:com.a", "body:com.a:true", "finished:true:batch=false"), run.events.toList())
        guard.assertIdle()
    }

    @Test
    fun `busy item is skipped without taking or dropping its holder's lock`() {
        val guard = PackageOpGuard()
        assertTrue(guard.tryBeginGlobalBatch())
        assertTrue(guard.tryBeginPackageOpWhileBatch(dirOf("com.b"), "0:com.b"))
        val run = start(guard, scope())
        assertFalse(run.await())
        Thread.sleep(50)
        assertEquals(
            listOf(
                "item:com.a", "body:com.a:true",
                "item:com.b", "busy:com.b",
                "item:com.c", "body:com.c:true",
                "finished:false:batch=false",
            ),
            run.events.toList(),
        )
        assertTrue(guard.isBusy(dirOf("com.b")))
        guard.endPackageOp(dirOf("com.b"), "0:com.b")
        guard.assertIdle()
    }

    @Test
    fun `a duplicated onFinish does not start a second chain`() {
        val guard = PackageOpGuard()
        assertTrue(guard.tryBeginGlobalBatch())
        val run = start(guard, scope(), onFinishTwice = true)
        assertFalse(run.await())
        Thread.sleep(100)
        assertEquals(1, run.events.count { it.startsWith("finished") })
        assertEquals(1, run.events.count { it == "body:com.c:true" })
        guard.assertIdle()
    }
}
