package tiiehenry.android.app.snapshot.main.launch.batch

import android.util.Log
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import tiiehenry.android.app.snapshot.archive.make.TaskSession
import tiiehenry.android.app.snapshot.group.ArchivedApp
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** One line of a batch's success or failure list; [app] supplies the icon when known. */
data class BatchResultRow(
    val app: ArchivedApp?,
    val label: String,
    val packageName: String,
    val detail: String,
    val error: Exception? = null,
)

data class BatchFinish(val elapsedMs: Long, val cancelled: Boolean)

/**
 * What the progress dialog of the running (or just finished) global batch shows. It lives in the
 * process, so a recreated Activity shows the same dialog again (AS-39).
 *
 * @param forceCancel whether a second stop interrupts the current item; otherwise it equals the first stop.
 */
data class BatchProgressState(
    val id: Long,
    val total: Int,
    val forceCancel: Boolean,
    val position: Int = 0,
    val label: String = "",
    val packageName: String = "",
    val currentItem: String = "",
    val succeeded: List<BatchResultRow> = emptyList(),
    val failed: List<BatchResultRow> = emptyList(),
    val stopRequested: Boolean = false,
    val finished: BatchFinish? = null,
)

/**
 * Progress and result of the global batch. A finished batch stays until the user closes its result
 * ([consume]), so a result that arrives while no Activity is started is shown when one starts, once.
 */
class BatchProgressStore {
    private val _state = MutableStateFlow<BatchProgressState?>(null)
    val state: StateFlow<BatchProgressState?> = _state
    private val sessions = ConcurrentHashMap<Long, TaskSession>()
    private val ids = AtomicLong()

    /** Replaces any previous state, including an unconsumed result: the caller already holds the global batch lock. */
    fun start(total: Int, session: TaskSession, forceCancel: Boolean): Long {
        val id = ids.incrementAndGet()
        sessions.clear()
        sessions[id] = session
        _state.value = BatchProgressState(id = id, total = total, forceCancel = forceCancel)
        return id
    }

    /** Ignored once [id] is no longer the current batch or has finished. */
    fun update(id: Long, transform: (BatchProgressState) -> BatchProgressState) {
        _state.update { current ->
            if (current == null || current.id != id || current.finished != null) current else transform(current)
        }
    }

    fun addSucceeded(id: Long, row: BatchResultRow) = update(id) { it.copy(succeeded = it.succeeded + row) }

    fun addFailed(id: Long, row: BatchResultRow) = update(id) { it.copy(failed = it.failed + row) }

    /** First press: stop before the next item. Later presses: force cancel when the batch allows it. */
    fun requestStop(id: Long) {
        val session = sessions[id] ?: return
        val current = _state.value?.takeIf { it.id == id && it.finished == null } ?: return
        if (current.stopRequested) session.cancel(force = current.forceCancel) else session.cancel()
        update(id) { it.copy(stopRequested = true) }
    }

    fun finish(id: Long, elapsedMs: Long, cancelled: Boolean) {
        sessions.remove(id)
        _state.update { current ->
            if (current == null || current.id != id || current.finished != null) current
            else current.copy(finished = BatchFinish(elapsedMs, cancelled))
        }
    }

    /** True only for the first call on a finished [id]; the state is then cleared. */
    fun consume(id: Long): Boolean {
        var consumed = false
        _state.update { current ->
            consumed = current != null && current.id == id && current.finished != null
            if (consumed) null else current
        }
        return consumed
    }
}

/** Global batches run here instead of a screen's scope, so recreating or leaving the screen does not stop them. */
object BatchProgressCenter {
    val store = BatchProgressStore()

    val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, error ->
            Log.e("BatchProgressCenter", "batch coroutine failed", error)
        }
    )
}
