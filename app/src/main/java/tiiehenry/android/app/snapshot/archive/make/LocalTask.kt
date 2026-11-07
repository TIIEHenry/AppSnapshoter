package tiiehenry.android.app.snapshot.archive.make

import android.util.Log
import tiiehenry.android.snapshot.fs.CompressErrorCode
import tiiehenry.android.snapshot.task.ITaskHandler
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The `ITaskHandler` contract for short app-side steps (manifest, uninstall). [work] cannot be
 * interrupted, so `cancel()` only stops a run that has not begun. [work] fails by returning false
 * (`ERR_FAILED`) or throwing (`ERR_IO`).
 */
internal class LocalTaskRun(
    private val onError: (Exception) -> Unit = {},
    private val work: () -> Boolean,
) {
    private val started = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)

    fun start(): Int {
        if (!started.compareAndSet(false, true)) return CompressErrorCode.ERR_ALREADY_STARTED
        if (cancelled.get()) return CompressErrorCode.ERR_CANCELLED
        return try {
            if (work()) CompressErrorCode.OK else CompressErrorCode.ERR_FAILED
        } catch (e: Exception) {
            onError(e)
            CompressErrorCode.ERR_IO
        }
    }

    fun cancel() = cancelled.set(true)
}

internal fun localTask(id: String, work: () -> Boolean): ITaskHandler {
    val run = LocalTaskRun(onError = { Log.e("LocalTask", "$id failed", it) }, work = work)
    return object : ITaskHandler.Stub() {
        override fun id(): String = id
        override fun start(): Int = run.start()
        override fun cancel() = run.cancel()
    }
}
