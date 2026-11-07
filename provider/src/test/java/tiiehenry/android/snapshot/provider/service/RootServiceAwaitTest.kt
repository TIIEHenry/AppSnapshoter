package tiiehenry.android.snapshot.provider.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Supplier

/**
 * `IAppManager` and `IFileSystem` share one root binder and must reconnect the same way after it
 * dies: bind on the main thread, wait on the caller's thread, fail fast on the main thread.
 *
 * 验收：AS-36.1、AS-36.2。
 */
class RootServiceAwaitTest {

    private val main = Executors.newSingleThreadExecutor()
    private val mainThread = AtomicReference<Thread>()
    private val posts = AtomicInteger()

    init {
        main.submit { mainThread.set(Thread.currentThread()) }.get()
    }

    private fun gate(timeoutSeconds: Long = 5) = RootServiceAwait(
        { task -> posts.incrementAndGet(); main.execute(task) },
        { Thread.currentThread() === mainThread.get() },
        timeoutSeconds,
    )

    @Test fun `connected client is returned without binding`() {
        val service = Any()
        val result = gate().await(Supplier { service }, { fail("must not bind") }, { fail("must not wait") })
        assertSame(service, result)
        assertEquals(0, posts.get())
    }

    @Test fun `disconnected worker binds on the main thread and waits`() {
        val client = AtomicReference<Any?>()
        val bindThread = AtomicReference<Thread>()
        val service = Any()
        val result = gate().await(
            Supplier { client.get() },
            { bindThread.set(Thread.currentThread()) },
            { client.set(service) },
        )
        assertSame(service, result)
        assertSame(mainThread.get(), bindThread.get())
        assertEquals(1, posts.get())
    }

    @Test fun `main thread caller starts the bind and fails at once`() {
        val binds = AtomicInteger()
        val error = main.submit<Throwable?> {
            runCatching {
                gate().await(Supplier<Any?> { null }, { binds.incrementAndGet() }, { fail("must not wait on main") })
            }.exceptionOrNull()
        }.get(5, TimeUnit.SECONDS)
        assertTrue(error.toString(), error is IllegalStateException)
        main.submit {}.get(5, TimeUnit.SECONDS)
        assertEquals(1, binds.get())
    }

    @Test fun `concurrent callers share one posted bind`() {
        val gate = gate()
        val client = AtomicReference<Any?>()
        val service = Any()
        val release = CountDownLatch(1)
        val binds = AtomicInteger()
        val workers = Executors.newFixedThreadPool(3)
        main.execute { release.await(5, TimeUnit.SECONDS) }
        val results = (1..3).map {
            workers.submit<Any> {
                gate.await(Supplier { client.get() }, { binds.incrementAndGet() }, { client.set(service) })
            }
        }
        Thread.sleep(200)
        release.countDown()
        results.forEach { assertSame(service, it.get(5, TimeUnit.SECONDS)) }
        assertEquals(1, binds.get())
        workers.shutdown()
    }

    @Test fun `bind failure surfaces as IllegalStateException`() {
        try {
            gate().await(Supplier<Any?> { null }, { throw IllegalStateException("bindService failed") }, {})
            fail("expected failure")
        } catch (error: IllegalStateException) {
            assertEquals("bindService failed", error.cause?.message)
        }
    }

    @Test fun `bind that never connects fails instead of returning null`() {
        try {
            gate().await(Supplier<Any?> { null }, {}, {})
            fail("expected failure")
        } catch (error: IllegalStateException) {
            assertEquals("Root service not connected", error.message)
        }
    }
}
