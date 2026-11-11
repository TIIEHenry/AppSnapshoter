package tiiehenry.android.snapshot.provider.service

import android.content.ComponentName
import android.content.ServiceConnection
import android.os.IBinder
import java.util.concurrent.ExecutionException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Connection to one root service. Both root services use this class, so they share one set of
 * rules:
 *
 * - At most one bind attempt is outstanding. Requesting a bind while one is pending joins it.
 * - [bind] and [unbind] are posted to the main thread (libsu requires it). [await] on the main
 *   thread starts the bind and throws at once instead of blocking.
 * - Each attempt has a generation. Callbacks of an attempt that is no longer current are ignored;
 *   a late connect of such an attempt is unbound again.
 * - An attempt not connected [timeoutMillis] after it started is abandoned and unbound, so the
 *   next call starts over. If its bind was issued and nothing called back, [recover] is posted to
 *   the main thread after the unbind and before the next bind: libsu queues binds behind a root
 *   process launch that it never retries when that process dies before calling back.
 * - Death, disconnect or a binder found dead drops the connection and unbinds it; the next call
 *   rebinds.
 * - [onConnectionChanged] is posted to the main thread after the connected state changes.
 */
internal class RootServiceBinding<T : Any>(
    private val name: String,
    private val asInterface: (IBinder) -> T,
    private val bind: (ServiceConnection) -> Unit,
    private val unbind: (ServiceConnection) -> Unit,
    private val postToMain: (Runnable) -> Unit,
    private val onMainThread: () -> Boolean,
    private val onConnectionChanged: (Boolean) -> Unit = {},
    private val recover: () -> Unit = {},
    private val timeoutMillis: Long = BIND_TIMEOUT_MILLIS,
    private val log: (String) -> Unit = {},
) {
    private inner class Attempt(val generation: Int, val deadlineNanos: Long) : ServiceConnection {
        val future = CompletableFuture<T>()
        @Volatile var issued = false

        override fun onServiceConnected(component: ComponentName?, binder: IBinder?) = connected(this, binder)
        override fun onServiceDisconnected(component: ComponentName?) = lost(this, "disconnected")
        override fun onBindingDied(component: ComponentName?) = lost(this, "binding died")
        override fun onNullBinding(component: ComponentName?) = lost(this, "null binding")
    }

    private inner class Live(
        val attempt: Attempt,
        val binder: IBinder,
        val service: T,
        val recipient: IBinder.DeathRecipient,
    )

    private val lock = Any()
    private var generation = 0
    private var pending: Attempt? = null
    private var live: Live? = null

    /** True while the service binder is alive. Never binds. */
    fun isConnected(): Boolean = synchronized(lock) { live?.binder?.isBinderAlive == true }

    /** Starts a bind unless the service is connected or a bind is already pending. Any thread. */
    fun requestBind() {
        start()
    }

    /**
     * Returns the connected service, binding first when there is none. Off the main thread this
     * waits until the attempt connects or expires; on the main thread it starts the bind and
     * throws. Failures are [IllegalStateException].
     */
    fun await(): T {
        val attempt = start() ?: return liveService() ?: throw IllegalStateException("$name disconnected")
        check(!onMainThread()) { "$name reconnecting" }
        try {
            attempt.future.get(maxOf(0L, attempt.deadlineNanos - System.nanoTime()), TimeUnit.NANOSECONDS)
        } catch (error: TimeoutException) {
            val failure = IllegalStateException("$name did not connect within $timeoutMillis ms", error)
            val owned = synchronized(lock) { (pending === attempt).also { if (it) pending = null } }
            if (owned) expire(attempt, failure)
            throw failure
        } catch (error: ExecutionException) {
            throw IllegalStateException("$name bind failed", error.cause ?: error)
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IllegalStateException("Interrupted while binding $name", error)
        }
        return liveService() ?: throw IllegalStateException("$name disconnected while connecting")
    }

    private fun liveService(): T? {
        val dead = synchronized(lock) {
            val current = live ?: return null
            if (current.binder.isBinderAlive) return current.service
            live = null
            current
        }
        retire(dead, "binder dead")
        return null
    }

    /** Returns the attempt to wait on, or null when the service is connected. */
    private fun start(): Attempt? {
        if (liveService() != null) return null
        var expired: Attempt? = null
        val attempt = synchronized(lock) {
            if (live != null) return null
            pending?.let { current ->
                if (System.nanoTime() - current.deadlineNanos < 0) return current
                pending = null
                expired = current
            }
            Attempt(++generation, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis))
                .also { pending = it }
        }
        expired?.let { expire(it, IllegalStateException("$name did not connect within $timeoutMillis ms")) }
        log("bind #${attempt.generation}")
        postToMain(Runnable {
            if (synchronized(lock) { pending !== attempt }) return@Runnable
            try {
                bind(attempt)
                attempt.issued = true
            } catch (error: Exception) {
                abandon(attempt, error)
            }
        })
        return attempt
    }

    private fun connected(attempt: Attempt, binder: IBinder?) {
        if (synchronized(lock) { pending !== attempt }) {
            log("stale connection #${attempt.generation} unbound")
            // The unbind sent when the attempt was abandoned may have run before libsu registered
            // the connection, so a late connect would otherwise stay bound.
            postToMain(Runnable { runCatching { unbind(attempt) } })
            return
        }
        val service: T
        val recipient = IBinder.DeathRecipient { lost(attempt, "binder died") }
        try {
            checkNotNull(binder) { "$name returned a null binder" }
            service = asInterface(binder)
            binder.linkToDeath(recipient, 0)
        } catch (error: Exception) {
            abandon(attempt, error)
            return
        }
        val published = synchronized(lock) {
            if (pending !== attempt || !binder.isBinderAlive) {
                false
            } else {
                pending = null
                live = Live(attempt, binder, service, recipient)
                true
            }
        }
        if (!published) {
            runCatching { binder.unlinkToDeath(recipient, 0) }
            abandon(attempt, IllegalStateException("$name died before it was published"))
            return
        }
        attempt.future.complete(service)
        log("connected #${attempt.generation}")
        postToMain(Runnable { onConnectionChanged(true) })
    }

    private fun lost(attempt: Attempt, reason: String) {
        val dropped = synchronized(lock) {
            live?.takeIf { it.attempt === attempt }?.also { live = null }
        }
        if (dropped != null) {
            retire(dropped, reason)
        } else {
            abandon(attempt, IllegalStateException("$name $reason"))
        }
    }

    private fun abandon(attempt: Attempt, error: Exception) {
        val owned = synchronized(lock) { (pending === attempt).also { if (it) pending = null } }
        if (owned) finish(attempt, error, "failed: ${error.message}")
    }

    /** [attempt] must already be removed from [pending]. */
    private fun expire(attempt: Attempt, error: Exception) {
        finish(attempt, error, "expired")
        if (!attempt.issued) return
        log("bind #${attempt.generation} got no callback, recovering")
        postToMain(Runnable { runCatching { recover() }.onFailure { log("recover failed: $it") } })
    }

    private fun finish(attempt: Attempt, error: Exception, reason: String) {
        attempt.future.completeExceptionally(error)
        log("bind #${attempt.generation} $reason")
        postToMain(Runnable { runCatching { unbind(attempt) } })
    }

    private fun retire(dropped: Live, reason: String) {
        runCatching { dropped.binder.unlinkToDeath(dropped.recipient, 0) }
        log("connection #${dropped.attempt.generation} $reason")
        postToMain(Runnable { runCatching { unbind(dropped.attempt) } })
        postToMain(Runnable { onConnectionChanged(false) })
    }

    companion object {
        const val BIND_TIMEOUT_MILLIS = 15_000L
    }
}
