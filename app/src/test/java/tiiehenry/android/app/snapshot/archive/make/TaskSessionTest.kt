package tiiehenry.android.app.snapshot.archive.make

import android.os.IBinder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.snapshot.task.ITaskHandler

/** 验收：AS-07.3（强制取消立即中断当前任务）。 */
class TaskSessionTest {
    private class CountingTask(private val failCancel: Boolean = false) : ITaskHandler {
        var cancels = 0
        override fun id() = "t"
        override fun state() = 0
        override fun start() {}
        override fun cancel() {
            cancels++
            if (failCancel) throw IllegalStateException("binder died")
        }
        override fun asBinder(): IBinder? = null
    }

    @Test fun `normal cancel does not touch the attached task`() {
        val session = TaskSession()
        val task = CountingTask()
        session.attach(task)
        session.cancel()
        assertTrue(session.isCancelled)
        assertFalse(session.isForceCancelled)
        assertEquals(0, task.cancels)
    }

    @Test fun `force cancel cancels the attached task and counts as cancelled`() {
        val session = TaskSession()
        val task = CountingTask()
        session.attach(task)
        session.cancel(force = true)
        assertTrue(session.isCancelled)
        assertTrue(session.isForceCancelled)
        assertEquals(1, task.cancels)
    }

    @Test fun `attaching after force cancel cancels immediately`() {
        val session = TaskSession()
        session.cancel(force = true)
        val task = CountingTask()
        session.attach(task)
        assertEquals(1, task.cancels)
    }

    @Test fun `detached task is not cancelled`() {
        val session = TaskSession()
        val task = CountingTask()
        session.startAttached(task)
        session.cancel(force = true)
        assertEquals(0, task.cancels)
    }

    @Test fun `failing cancel on a dead task does not escape`() {
        val session = TaskSession()
        session.attach(CountingTask(failCancel = true))
        session.cancel(force = true)
        assertTrue(session.isForceCancelled)
    }
}
