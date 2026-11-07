package tiiehenry.android.snapshot.provider.service.handler

import java.util.concurrent.TimeUnit

/**
 * Running compress-side tar processes keyed by the stdout path the app passed to `callTarCli`.
 * The app side cannot reach the process otherwise, and a tar blocked reading its source never
 * sees the closed FIFO, so [stop] is the only way to end it from the app.
 */
internal class TarProcesses(
    private val graceMillis: Long = 2_000,
    private val rememberedStops: Int = 64,
) {
    private val running = HashMap<String, Process>()
    // A stop that arrives before tar starts is kept so that start is refused.
    private val early = object : LinkedHashMap<String, Unit>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>) = size > rememberedStops
    }
    private val stopped = HashSet<String>()

    /** False when [token] was already stopped; the caller then destroys [process] itself. */
    fun register(token: String, process: Process): Boolean = synchronized(this) {
        if (early.remove(token) != null) {
            stopped += token
            return false
        }
        running[token] = process
        true
    }

    /** Whether [token] ended through [stop]; clears it either way. */
    fun unregister(token: String): Boolean = synchronized(this) {
        running.remove(token)
        stopped.remove(token)
    }

    /** Returns at once; SIGKILL follows SIGTERM after the grace period on a daemon thread. */
    fun stop(token: String) {
        val process = synchronized(this) {
            val process = running[token]
            if (process == null) early[token] = Unit else stopped += token
            process
        } ?: return
        process.destroy()
        Thread {
            if (!process.waitFor(graceMillis, TimeUnit.MILLISECONDS)) process.destroyForcibly()
        }.apply { isDaemon = true }.start()
    }
}
