package tiiehenry.android.snapshot.provider.filesystem

import android.os.IBinder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.snapshot.file.ICompressCallback
import tiiehenry.android.snapshot.fs.CompressErrorCode
import java.util.concurrent.CopyOnWriteArrayList

/** 验收：AS-25.3；r03-3（返回即终态、恰好一次终态回调、终态后无进度）与 D2（错误码与回调一致）。 */
class TaskRunTest {
    internal class RecordingCallback(private val failOnDone: Boolean = false) : ICompressCallback {
        val events = CopyOnWriteArrayList<String>()
        override fun onStart() { events += "start" }
        override fun onProgress(bytesWritten: Long, bytesPerS: Long) { events += "progress" }
        override fun onDone(originSize: Long, targetSize: Long, md5: String?) {
            events += "done"
            if (failOnDone) error("cannot record data item")
        }
        override fun onError(code: Int, msg: String?) { events += "error:$code:$msg" }
        override fun asBinder(): IBinder? = null
        val terminals get() = events.filter { it == "done" || it.startsWith("error") }
    }

    @Test fun `an exception escaping the body ends the task once as ERR_IO`() {
        val callback = RecordingCallback()
        val run = TaskRun(callback, "cancelled") { _, events ->
            events.started()
            throw IllegalStateException("root connection closed")
        }
        assertEquals(CompressErrorCode.ERR_IO, run.start())
        assertEquals(listOf("start", "error:${CompressErrorCode.ERR_IO}:root connection closed"), callback.events)
    }

    @Test fun `a classified failure keeps its code`() {
        val callback = RecordingCallback()
        val run = TaskRun(callback, "cancelled") { _, _ ->
            throw CompressFailure(CompressErrorCode.ERR_TARGET_EXISTS, "target exists")
        }
        assertEquals(CompressErrorCode.ERR_TARGET_EXISTS, run.start())
        assertEquals(listOf("error:${CompressErrorCode.ERR_TARGET_EXISTS}:target exists"), callback.terminals)
    }

    @Test fun `success returns OK after exactly one onDone`() {
        val callback = RecordingCallback()
        val run = TaskRun(callback, "cancelled") { _, events -> events.done(1, 2, "md5") }
        assertEquals(CompressErrorCode.OK, run.start())
        assertEquals(listOf("done"), callback.terminals)
    }

    @Test fun `progress after the terminal callback is dropped`() {
        val callback = RecordingCallback()
        var late: TaskEvents? = null
        val run = TaskRun(callback, "cancelled") { _, events ->
            late = events
            events.progress(1, 1)
            events.done(1, 1, "md5")
        }
        run.start()
        late!!.progress(2, 2)
        late!!.started()
        assertEquals(listOf("progress", "done"), callback.events)
    }

    @Test fun `a throwing onDone fails the task with one onError after it`() {
        val callback = RecordingCallback(failOnDone = true)
        val run = TaskRun(callback, "cancelled") { _, events -> events.done(1, 1, "md5") }
        assertEquals(CompressErrorCode.ERR_IO, run.start())
        assertEquals(listOf("done", "error:${CompressErrorCode.ERR_IO}:cannot record data item"), callback.events)
    }

    @Test fun `a body that returns without a result is a failure`() {
        val callback = RecordingCallback()
        assertEquals(CompressErrorCode.ERR_FAILED, TaskRun(callback, "cancelled") { _, _ -> }.start())
        assertEquals(1, callback.terminals.size)
    }

    @Test fun `a second start runs nothing and reports nothing`() {
        val callback = RecordingCallback()
        var runs = 0
        val run = TaskRun(callback, "cancelled") { _, events -> runs++; events.done(0, 0, "") }
        run.start()
        assertEquals(CompressErrorCode.ERR_ALREADY_STARTED, run.start())
        assertEquals(1, runs)
        assertEquals(listOf("done"), callback.events)
    }

    @Test fun `cancel before start returns ERR_CANCELLED without running the body`() {
        val callback = RecordingCallback()
        var ran = false
        val run = TaskRun(callback, "Compression cancelled") { _, _ -> ran = true }
        run.cancel()
        assertEquals(CompressErrorCode.ERR_CANCELLED, run.start())
        assertFalse(ran)
        assertEquals(listOf("error:${CompressErrorCode.ERR_CANCELLED}:Compression cancelled"), callback.events)
    }

    @Test fun `cancellation wins over the failure it causes`() {
        val callback = RecordingCallback()
        lateinit var run: TaskRun
        run = TaskRun(callback, "cancelled") { _, _ ->
            run.cancel()
            throw CompressFailure(CompressErrorCode.ERR_TAR_FAILED, "Tar command failed with exit code: 141")
        }
        assertEquals(CompressErrorCode.ERR_CANCELLED, run.start())
        assertEquals(listOf("error:${CompressErrorCode.ERR_CANCELLED}:cancelled"), callback.terminals)
    }

    @Test fun `a cancel after the result is published does not undo it`() {
        val callback = RecordingCallback()
        lateinit var run: TaskRun
        run = TaskRun(callback, "cancelled") { _, events ->
            events.done(1, 1, "")
            run.cancel()
        }
        assertEquals(CompressErrorCode.OK, run.start())
        assertTrue(run.cancellation.cancelled.get())
        assertEquals(listOf("done"), callback.terminals)
    }

    @Test fun `a tar that failed on its own is the cause and carries its stderr`() {
        val failure = tarCompressFailure(
            tarError = CompressFailure(CompressErrorCode.ERR_TAR_FAILED, "Tar command failed with exit code: 2"),
            readerError = java.io.IOException("Pipe closed"),
            thrown = java.io.IOException("Pipe closed"),
            stderr = "tar: ./db: Cannot open: Permission denied\n",
        ) as CompressFailure
        assertEquals(CompressErrorCode.ERR_TAR_FAILED, failure.code)
        assertEquals("Tar command failed with exit code: 2: tar: ./db: Cannot open: Permission denied", failure.message)
    }

    @Test fun `a stopped tar is not the cause of the reader failure that stopped it`() {
        val disk = CompressFailure(CompressErrorCode.ERR_ZSTD_FAILED, "No space left on device")
        val failure = tarCompressFailure(
            tarError = CompressFailure(CompressErrorCode.ERR_CANCELLED, "tar was stopped"),
            readerError = disk,
            thrown = CompressFailure(CompressErrorCode.ERR_CANCELLED, "tar was stopped"),
            stderr = "",
        )
        assertEquals(disk, failure)
    }

    @Test fun `codes map from exceptions with cancellation first`() {
        assertEquals(CompressErrorCode.ERR_CANCELLED, taskErrorCode(CompressFailure(CompressErrorCode.ERR_IO, ""), cancelled = true))
        assertEquals(CompressErrorCode.ERR_CANCELLED, taskErrorCode(kotlinx.coroutines.CancellationException(), cancelled = false))
        assertEquals(CompressErrorCode.ERR_ARGV_REJECTED, taskErrorCode(CompressFailure(CompressErrorCode.ERR_ARGV_REJECTED, ""), cancelled = false))
        assertEquals(CompressErrorCode.ERR_IO, taskErrorCode(IllegalStateException(), cancelled = false))
    }
}
