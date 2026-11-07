package tiiehenry.android.snapshot.provider.service

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.Supplier

/**
 * Returns a connected service, starting a bind when there is none. `IServiceClient.fetchRemote`
 * only runs on the main thread and `waitFetch` never does, so the bind is posted to the main
 * thread and awaited by the caller. A caller on the main thread still triggers the bind but fails
 * at once instead of blocking. Concurrent callers share one posted bind.
 */
internal class RootServiceAwait @JvmOverloads constructor(
    private val postToMain: Consumer<Runnable>,
    private val onMainThread: BooleanSupplier,
    private val bindStartTimeoutSeconds: Long = 10,
) {
    private val lock = Any()
    private var binding: CompletableFuture<Unit>? = null

    fun <T : Any> await(connected: Supplier<T?>, startBind: Runnable, waitBind: Runnable): T {
        connected.get()?.let { return it }
        val started = synchronized(lock) {
            binding ?: CompletableFuture<Unit>().also { pending ->
                binding = pending
                postToMain.accept(Runnable {
                    try {
                        if (connected.get() == null) startBind.run()
                        pending.complete(Unit)
                    } catch (error: Exception) {
                        pending.completeExceptionally(error)
                    }
                })
            }
        }
        check(!onMainThread.asBoolean) { "Root service reconnecting" }
        try {
            started.get(bindStartTimeoutSeconds, TimeUnit.SECONDS)
            waitBind.run()
        } catch (error: ExecutionException) {
            throw IllegalStateException("Root service bind failed", error.cause ?: error)
        } catch (error: TimeoutException) {
            throw IllegalStateException("Root service bind did not start", error)
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IllegalStateException("Interrupted while binding root service", error)
        } finally {
            synchronized(lock) { if (binding === started) binding = null }
        }
        return checkNotNull(connected.get()) { "Root service not connected" }
    }
}
