package tiiehenry.android.app.snapshot.main.launch.batch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.app.snapshot.archive.make.TaskSession

/** 验收：AS-39.1、AS-39.2。批处理进度在进程里，界面重建后照样能读；结束的结果只交给界面一次。 */
class BatchProgressStoreTest {
    private fun row(name: String) = BatchResultRow(null, name, name, name)

    @Test fun `progress and result lists stay readable until the result is consumed`() {
        val store = BatchProgressStore()
        val id = store.start(total = 2, session = TaskSession(), forceCancel = true)
        store.update(id) { it.copy(position = 1, label = "A") }
        store.addSucceeded(id, row("a"))
        store.addFailed(id, row("b"))

        val running = store.state.value!!
        assertEquals(1, running.position)
        assertEquals("A", running.label)
        assertNull(running.finished)

        store.finish(id, elapsedMs = 1500, cancelled = false)
        val finished = store.state.value!!
        assertEquals(BatchFinish(1500, false), finished.finished)
        assertEquals(listOf("a"), finished.succeeded.map { it.label })
        assertEquals(listOf("b"), finished.failed.map { it.label })
    }

    @Test fun `a result is consumed once and only after it finished`() {
        val store = BatchProgressStore()
        val id = store.start(total = 1, session = TaskSession(), forceCancel = true)
        assertFalse(store.consume(id))
        assertEquals(id, store.state.value?.id)

        store.finish(id, 10, cancelled = false)
        assertFalse(store.consume(id + 1))
        assertTrue(store.consume(id))
        assertNull(store.state.value)
        assertFalse(store.consume(id))
    }

    @Test fun `a finished or replaced batch ignores late updates`() {
        val store = BatchProgressStore()
        val first = store.start(total = 1, session = TaskSession(), forceCancel = true)
        store.finish(first, 10, cancelled = true)
        store.addSucceeded(first, row("late"))
        store.finish(first, 99, cancelled = false)
        assertEquals(BatchFinish(10, true), store.state.value?.finished)
        assertTrue(store.state.value!!.succeeded.isEmpty())

        val second = store.start(total = 3, session = TaskSession(), forceCancel = false)
        store.update(first) { it.copy(label = "stale") }
        assertEquals(second, store.state.value?.id)
        assertEquals("", store.state.value?.label)
        assertFalse(store.consume(first))
    }

    @Test fun `the first stop stops before the next item and a second stop forces only when allowed`() {
        val store = BatchProgressStore()
        val restore = TaskSession()
        val id = store.start(total = 2, session = restore, forceCancel = true)
        store.requestStop(id)
        assertTrue(restore.isCancelled)
        assertFalse(restore.isForceCancelled)
        assertTrue(store.state.value!!.stopRequested)
        store.requestStop(id)
        assertTrue(restore.isForceCancelled)

        val export = TaskSession()
        val exportId = store.start(total = 2, session = export, forceCancel = false)
        store.requestStop(exportId)
        store.requestStop(exportId)
        assertTrue(export.isCancelled)
        assertFalse(export.isForceCancelled)

        val finished = TaskSession()
        val finishedId = store.start(total = 1, session = finished, forceCancel = true)
        store.finish(finishedId, 1, cancelled = false)
        store.requestStop(finishedId)
        assertFalse(finished.isCancelled)
        assertFalse(store.state.value!!.stopRequested)
    }
}
