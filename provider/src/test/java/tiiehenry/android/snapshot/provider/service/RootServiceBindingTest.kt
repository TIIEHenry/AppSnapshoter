package tiiehenry.android.snapshot.provider.service

import android.content.ServiceConnection
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.FileDescriptor
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Both root services go through one binding state machine: one outstanding bind, bind posted to
 * the main thread, the caller waits off the main thread and fails fast on it, stale callbacks are
 * ignored, and a dead connection is unbound and rebound on the next call. A bind that was issued
 * and never called back runs the recovery between its unbind and the next bind.
 *
 * 验收：AS-36.1、AS-36.2、AS-37.1、AS-37.2、AS-37.3、AS-37.4。
 */
class RootServiceBindingTest {

    private val main = Executors.newSingleThreadExecutor()
    private val mainThread = AtomicReference<Thread>()
    private val bound = Collections.synchronizedList(mutableListOf<ServiceConnection>())
    private val bindThreads = Collections.synchronizedList(mutableListOf<Thread>())
    private val unbound = Collections.synchronizedList(mutableListOf<ServiceConnection>())
    private val changes = Collections.synchronizedList(mutableListOf<Boolean>())
    /** Main-thread order of bind, unbind and recover calls. */
    private val events = Collections.synchronizedList(mutableListOf<String>())

    /** Runs on the main thread for every bind; null leaves the attempt pending. */
    @Volatile private var onBind: ((ServiceConnection) -> Unit)? = null

    init {
        main.submit { mainThread.set(Thread.currentThread()) }.get()
    }

    @After fun shutdown() {
        main.shutdownNow()
    }

    private fun binding(timeoutMillis: Long = 5_000) = RootServiceBinding(
        name = "test",
        asInterface = { binder: IBinder -> binder },
        bind = { connection ->
            bound += connection
            bindThreads += Thread.currentThread()
            events += "bind ${bound.size}"
            onBind?.invoke(connection)
        },
        unbind = { connection ->
            unbound += connection
            events += "unbind ${bound.indexOf(connection) + 1}"
        },
        postToMain = { task -> main.execute(task) },
        onMainThread = { Thread.currentThread() === mainThread.get() },
        onConnectionChanged = { connected -> changes += connected },
        recover = {
            check(Thread.currentThread() === mainThread.get()) { "recover off the main thread" }
            events += "recover"
        },
        timeoutMillis = timeoutMillis,
    )

    private fun recoveries() = events.count { it == "recover" }

    private fun awaitTimeout(binding: RootServiceBinding<IBinder>) {
        try {
            binding.await()
            fail("expected timeout")
        } catch (error: IllegalStateException) {
            assertTrue(error.message, error.message!!.contains("did not connect"))
        }
    }

    private fun flushMain() = main.submit {}.get(5, TimeUnit.SECONDS)

    private fun connectEachBindTo(vararg binders: FakeBinder) {
        val queue = ArrayDeque(binders.toList())
        onBind = { connection -> connection.onServiceConnected(null, queue.removeFirst()) }
    }

    @Test fun `connected service is returned without binding again`() {
        val binder = FakeBinder()
        connectEachBindTo(binder)
        val binding = binding()
        assertSame(binder, binding.await())
        assertSame(binder, binding.await())
        assertEquals(1, bound.size)
        assertTrue(binding.isConnected())
    }

    @Test fun `worker binds on the main thread and waits`() {
        val binder = FakeBinder()
        connectEachBindTo(binder)
        assertSame(binder, binding().await())
        assertEquals(listOf(mainThread.get()), bindThreads.toList())
    }

    @Test fun `main thread caller starts the bind and fails at once`() {
        val binding = binding()
        val error = main.submit<Throwable> {
            runCatching { binding.await() }.exceptionOrNull() ?: AssertionError("await returned on the main thread")
        }.get(5, TimeUnit.SECONDS)
        assertTrue(error.toString(), error is IllegalStateException)
        flushMain()
        assertEquals(1, bound.size)
    }

    @Test fun `main thread caller gets a connected service without blocking`() {
        val binder = FakeBinder()
        connectEachBindTo(binder)
        val binding = binding()
        binding.await()
        assertSame(binder, main.submit<IBinder> { binding.await() }.get(5, TimeUnit.SECONDS))
    }

    @Test fun `concurrent callers share one bind`() {
        val binder = FakeBinder()
        connectEachBindTo(binder)
        val binding = binding()
        val release = CountDownLatch(1)
        main.execute { release.await(5, TimeUnit.SECONDS) }
        val workers = Executors.newFixedThreadPool(3)
        val results = (1..3).map { workers.submit<IBinder> { binding.await() } }
        Thread.sleep(200)
        release.countDown()
        results.forEach { assertSame(binder, it.get(5, TimeUnit.SECONDS)) }
        assertEquals(1, bound.size)
        workers.shutdown()
    }

    @Test fun `repeated bind requests while pending do not restart the bind`() {
        val binding = binding()
        repeat(3) { binding.requestBind() }
        flushMain()
        assertEquals(1, bound.size)
        assertTrue(unbound.isEmpty())
        val binder = FakeBinder()
        bound.single().onServiceConnected(null, binder)
        assertSame(binder, binding.await())
        assertEquals(1, bound.size)
    }

    @Test fun `bind failure surfaces as IllegalStateException and the next call binds again`() {
        onBind = { throw IllegalStateException("bindService failed") }
        val binding = binding()
        try {
            binding.await()
            fail("expected failure")
        } catch (error: IllegalStateException) {
            assertEquals("bindService failed", error.cause?.message)
        }
        val binder = FakeBinder()
        connectEachBindTo(binder)
        assertSame(binder, binding.await())
        assertEquals(2, bound.size)
        flushMain()
        assertEquals("a failed bind call is not a hung launch", 0, recoveries())
    }

    @Test fun `issued bind with no callback recovers after the unbind, and the next call binds again`() {
        val binding = binding(timeoutMillis = 200)
        awaitTimeout(binding)
        flushMain()
        assertEquals(listOf("bind 1", "unbind 1", "recover"), events.toList())

        val binder = FakeBinder()
        connectEachBindTo(binder)
        assertSame(binder, binding.await())
        assertEquals(listOf("bind 1", "unbind 1", "recover", "bind 2"), events.toList())
    }

    @Test fun `every consecutive timeout unbinds, recovers and binds anew`() {
        val binding = binding(timeoutMillis = 150)
        repeat(3) { awaitTimeout(binding) }
        flushMain()
        assertEquals(3, bound.toSet().size)
        assertEquals(bound.toList(), unbound.toList())
        assertEquals(
            listOf("bind 1", "unbind 1", "recover", "bind 2", "unbind 2", "recover", "bind 3", "unbind 3", "recover"),
            events.toList(),
        )

        // Queued binds of abandoned attempts are served once a root process answers.
        bound.forEach { it.onServiceConnected(null, FakeBinder()) }
        val binder = FakeBinder()
        connectEachBindTo(binder)
        assertSame(binder, binding.await())
        flushMain()
        assertEquals(4, bound.size)
        assertEquals(bound.take(3) + bound.take(3), unbound.toList())
        assertTrue(binding.isConnected())
    }

    @Test fun `expired attempt found by the next request recovers before rebinding`() {
        val binding = binding(timeoutMillis = 100)
        binding.requestBind()
        flushMain()
        Thread.sleep(150)
        binding.requestBind()
        flushMain()
        assertEquals(listOf("bind 1", "unbind 1", "recover", "bind 2"), events.toList())
    }

    @Test fun `attempt that expires before its bind ran does not recover`() {
        val binding = binding(timeoutMillis = 150)
        val release = CountDownLatch(1)
        main.execute { release.await(5, TimeUnit.SECONDS) }
        awaitTimeout(binding)
        release.countDown()
        flushMain()
        assertTrue(bound.isEmpty())
        assertEquals(0, recoveries())
    }

    @Test fun `attempt that never connects expires, is unbound, and its late callback is ignored`() {
        val binding = binding(timeoutMillis = 200)
        try {
            binding.await()
            fail("expected timeout")
        } catch (error: IllegalStateException) {
            assertTrue(error.message, error.message!!.contains("did not connect"))
        }
        flushMain()
        val stale = bound.single()
        assertEquals(listOf(stale), unbound.toList())

        stale.onServiceConnected(null, FakeBinder())
        assertFalse(binding.isConnected())
        flushMain()
        assertEquals(listOf(stale, stale), unbound.toList())

        val binder = FakeBinder()
        connectEachBindTo(binder)
        assertSame(binder, binding.await())
        assertEquals(2, bound.size)
    }

    @Test fun `expired attempt left by a main thread caller is replaced on the next call`() {
        val binding = binding(timeoutMillis = 100)
        binding.requestBind()
        flushMain()
        Thread.sleep(150)
        val binder = FakeBinder()
        connectEachBindTo(binder)
        assertSame(binder, binding.await())
        flushMain()
        assertEquals(2, bound.size)
        assertEquals(listOf(bound.first()), unbound.toList())
    }

    @Test fun `binder death drops and unbinds the connection, the next call rebinds`() {
        val first = FakeBinder()
        val second = FakeBinder()
        connectEachBindTo(first, second)
        val binding = binding()
        assertSame(first, binding.await())

        first.die()
        assertFalse(binding.isConnected())
        flushMain()
        assertEquals(listOf(bound.first()), unbound.toList())

        assertSame(second, binding.await())
        assertEquals(2, bound.size)
        flushMain()
        assertEquals(listOf(true, false, true), changes.toList())
    }

    @Test fun `binder found dead without a death callback is rebound`() {
        val first = FakeBinder()
        val second = FakeBinder()
        connectEachBindTo(first, second)
        val binding = binding()
        binding.await()
        first.alive = false
        assertSame(second, binding.await())
        flushMain()
        assertEquals(listOf(bound.first()), unbound.toList())
    }

    @Test fun `late disconnect of a replaced connection does not drop the new one`() {
        val first = FakeBinder()
        val second = FakeBinder()
        connectEachBindTo(first, second)
        val binding = binding()
        binding.await()
        first.die()
        binding.await()
        bound.first().onServiceDisconnected(null)
        assertTrue(binding.isConnected())
    }

    @Test fun `disconnect before connecting fails the waiter`() {
        onBind = { connection -> connection.onServiceDisconnected(null) }
        try {
            binding().await()
            fail("expected failure")
        } catch (error: IllegalStateException) {
            assertEquals("test disconnected", error.cause?.message)
        }
    }

    @Test fun `binder that dies before it is published is not handed out`() {
        val binder = FakeBinder().apply { alive = false }
        connectEachBindTo(binder)
        val binding = binding()
        try {
            binding.await()
            fail("expected failure")
        } catch (error: IllegalStateException) {
            assertFalse(binding.isConnected())
        }
    }

    private class FakeBinder : IBinder {
        @Volatile var alive = true
        @Volatile private var recipient: IBinder.DeathRecipient? = null

        fun die() {
            alive = false
            recipient?.binderDied()
        }

        override fun getInterfaceDescriptor(): String = "fake"
        override fun pingBinder(): Boolean = alive
        override fun isBinderAlive(): Boolean = alive
        override fun queryLocalInterface(descriptor: String): IInterface? = null
        override fun dump(fd: FileDescriptor, args: Array<out String>?) {}
        override fun dumpAsync(fd: FileDescriptor, args: Array<out String>?) {}
        override fun transact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean = false

        override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) {
            check(alive) { "dead" }
            this.recipient = recipient
        }

        override fun unlinkToDeath(recipient: IBinder.DeathRecipient, flags: Int): Boolean {
            if (this.recipient !== recipient) return false
            this.recipient = null
            return true
        }
    }
}
