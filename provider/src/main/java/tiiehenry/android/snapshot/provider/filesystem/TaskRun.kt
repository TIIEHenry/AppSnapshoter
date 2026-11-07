package tiiehenry.android.snapshot.provider.filesystem

import kotlinx.coroutines.CancellationException
import tiiehenry.android.snapshot.file.ICompressCallback
import tiiehenry.android.snapshot.fs.CompressErrorCode
import tiiehenry.android.snapshot.task.ITaskHandler
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/** A classified failure; [code] is a negative [CompressErrorCode]. */
internal class CompressFailure(val code: Int, message: String) : IOException(message)

/** What a task body may report. [done] must be its last action on success. */
internal interface TaskEvents {
    fun started()
    fun progress(bytesWritten: Long, bytesPerSecond: Long)
    fun done(originSize: Long, targetSize: Long, md5: String)
}

internal fun taskErrorCode(error: Throwable?, cancelled: Boolean): Int = when {
    cancelled || error is CancellationException -> CompressErrorCode.ERR_CANCELLED
    error is CompressFailure -> error.code
    else -> CompressErrorCode.ERR_IO
}

/**
 * The `ITaskHandler` contract for every compressor: at most one run, exactly one terminal
 * callback, no progress after it, and the code [start] returns equals the one passed to
 * `onError`. Plain class so the contract is testable without Binder.
 */
internal class TaskRun(
    private val callback: ICompressCallback?,
    private val cancelledMessage: String,
    val cancellation: TaskCancellation = TaskCancellation(),
    private val body: (TaskCancellation, TaskEvents) -> Unit,
) {
    private val started = AtomicBoolean(false)
    private val lock = Any()
    private var ended = false
    private var succeeded = false

    private val events = object : TaskEvents {
        override fun started() = synchronized(lock) {
            if (!ended) callback?.onStart()
        }

        override fun progress(bytesWritten: Long, bytesPerSecond: Long) = synchronized(lock) {
            if (!ended) callback?.onProgress(bytesWritten, bytesPerSecond)
        }

        override fun done(originSize: Long, targetSize: Long, md5: String) = synchronized(lock) {
            check(!ended) { "task already ended" }
            callback?.onDone(originSize, targetSize, md5)
            ended = true
            succeeded = true
        }
    }

    fun start(): Int {
        if (!started.compareAndSet(false, true)) return CompressErrorCode.ERR_ALREADY_STARTED
        val error = try {
            cancellation.ensureActive()
            body(cancellation, events)
            null
        } catch (e: Exception) {
            e
        }
        synchronized(lock) {
            if (succeeded) return CompressErrorCode.OK
            ended = true
        }
        val cancelled = cancellation.cancelled.get()
        val code = if (error == null && !cancelled) CompressErrorCode.ERR_FAILED else taskErrorCode(error, cancelled)
        val message = when {
            code == CompressErrorCode.ERR_CANCELLED -> cancelledMessage
            error == null -> "task ended without a result"
            else -> error.message?.takeIf { it.isNotEmpty() } ?: error.javaClass.simpleName
        }
        callback?.onError(code, message)
        return code
    }

    fun cancel() = cancellation.cancel()
}

internal fun compressTask(
    id: String,
    callback: ICompressCallback?,
    cancelledMessage: String,
    body: (TaskCancellation, TaskEvents) -> Unit,
): ITaskHandler {
    val run = TaskRun(callback, cancelledMessage, body = body)
    return object : ITaskHandler.Stub() {
        override fun id(): String = id
        override fun start(): Int = run.start()
        override fun cancel() = run.cancel()
    }
}
