package tiiehenry.android.app.snapshot.archive.make

import tiiehenry.android.snapshot.task.ITaskHandler
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 用户对一次批处理、一次存档或一次恢复的取消意图。普通取消只阻止下一项开始；强制取消还会立即中断已附着的
 * [ITaskHandler]。用户取消只经这里传入，不经协程 `Job.cancel()`（AS-07、AS-25），业务层不在它之外另设取消标志。
 */
class TaskSession {
    private val cancelled = AtomicBoolean(false)
    private val forceCancelled = AtomicBoolean(false)
    private val handler = AtomicReference<ITaskHandler?>(null)

    /** 强制取消也算取消。 */
    val isCancelled: Boolean get() = cancelled.get()
    val isForceCancelled: Boolean get() = forceCancelled.get()

    fun cancel(force: Boolean = false) {
        cancelled.set(true)
        if (!force) return
        forceCancelled.set(true)
        handler.get()?.let(::cancelQuietly)
    }

    /** 在 `start()` 之前调用；已强制取消时立即中断，`start()` 随即以失败返回。 */
    fun attach(task: ITaskHandler) {
        handler.set(task)
        if (forceCancelled.get()) cancelQuietly(task)
    }

    fun detach() {
        handler.set(null)
    }

    /**
     * [ITaskHandler.start] 是阻塞调用，期间强制取消经 [attach] 的 handler 中断它。
     * 返回 `start()` 的错误码；被强制取消中断时是 `CompressErrorCode.ERR_CANCELLED`。
     */
    fun startAttached(task: ITaskHandler): Int {
        attach(task)
        return try {
            task.start()
        } finally {
            detach()
        }
    }

    private fun cancelQuietly(task: ITaskHandler) {
        // The root service may already be gone; the task then cannot publish anyway.
        runCatching { task.cancel() }
    }
}
