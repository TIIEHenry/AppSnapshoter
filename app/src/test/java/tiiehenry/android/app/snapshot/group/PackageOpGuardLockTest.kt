package tiiehenry.android.app.snapshot.group
// 验收：AS-05.4。

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.archive.restore.requirePackageOpHeld

/** 验收：AS-05.1。 */
class PackageOpGuardLockTest {

    private val dir = "/sdcard/Snapshot/group/com.example"

    private fun PackageOpGuard.assertIdle() {
        assertFalse(isBusy())
        assertTrue(tryBeginGlobalBatch())
        endGlobalBatch()
        assertTrue(tryBeginPackageOp(dir))
        endPackageOp(dir)
    }

    @Test
    fun `while a single op runs, global batch and the same dir are refused`() = runBlocking {
        val guard = PackageOpGuard()
        val result = guard.withPackageOp(dir, busy = "busy") {
            assertFalse(guard.tryBeginGlobalBatch())
            assertFalse(guard.tryBeginPackageOp("$dir/"))
            assertTrue(guard.isBusy(dir))
            assertTrue(guard.tryBeginPackageOp("/sdcard/Snapshot/group/other"))
            guard.endPackageOp("/sdcard/Snapshot/group/other")
            "done"
        }
        assertEquals("done", result)
        guard.assertIdle()
    }

    @Test
    fun `exception inside the op releases the dir`() = runBlocking {
        val guard = PackageOpGuard()
        val thrown = runCatching {
            guard.withPackageOp(dir, busy = Unit) { error("restore failed") }
        }.exceptionOrNull()
        assertEquals("restore failed", thrown?.message)
        guard.assertIdle()
    }

    @Test
    fun `cancelling the caller releases the dir`() = runBlocking {
        val guard = PackageOpGuard()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val entered = CompletableDeferred<Unit>()
        val job = scope.launch {
            guard.withPackageOp(dir, busy = Unit) {
                entered.complete(Unit)
                awaitCancellation()
            }
        }
        entered.await()
        assertFalse(guard.tryBeginGlobalBatch())
        scope.cancel()
        job.join()
        assertTrue(job.isCancelled)
        guard.assertIdle()
    }

    @Test
    fun `global batch or a held dir returns busy without running the block`() = runBlocking {
        val guard = PackageOpGuard()
        assertTrue(guard.tryBeginGlobalBatch())
        var ran = false
        assertEquals(false, guard.withPackageOp(dir, busy = false) { ran = true; true })
        guard.endGlobalBatch()

        assertTrue(guard.tryBeginPackageOp(dir))
        assertEquals(null, guard.withPackageOp<Boolean?>(dir, busy = null) { ran = true; true })
        guard.endPackageOp(dir)

        assertFalse(ran)
        guard.assertIdle()
    }

    @Test
    fun `alreadyHeld runs under the caller's lock without re-entering it`() = runBlocking {
        val guard = PackageOpGuard()
        assertTrue(guard.tryBeginGlobalBatch())
        val result = guard.withPackageOp(dir, busy = false, alreadyHeld = true) { true }
        assertTrue(result)
        assertTrue(guard.isGlobalBatchRunning())
        guard.endGlobalBatch()
        guard.assertIdle()
    }

    @Test
    fun `busy message distinguishes batch from a single app op`() {
        val guard = PackageOpGuard()
        assertTrue(guard.tryBeginPackageOp(dir))
        assertEquals(R.string.package_operation_busy, guard.busyMessageRes())
        guard.endPackageOp(dir)
        assertTrue(guard.tryBeginGlobalBatch())
        assertEquals(R.string.batch_operation_in_progress, guard.busyMessageRes())
        guard.endGlobalBatch()
    }

    /** 验收：AS-05.1。 */
    @Test
    fun `busy reason names batch, this app, or any app`() {
        val guard = PackageOpGuard()
        assertTrue(guard.tryBeginPackageOp(dir))
        assertEquals(BusyReason.PACKAGE, guard.busyReason())
        assertEquals(BusyReason.ANY_PACKAGE, guard.busyReason(packageScoped = false))
        assertEquals(R.string.package_operation_busy_any, BusyReason.ANY_PACKAGE.messageRes)
        guard.endPackageOp(dir)
        assertTrue(guard.tryBeginGlobalBatch())
        assertEquals(BusyReason.BATCH, guard.busyReason())
        assertEquals(BusyReason.BATCH, guard.busyReason(packageScoped = false))
        guard.endGlobalBatch()
    }

    private val sharedDir = "/sdcard/Snapshot/shared/com.example"
    private val app0 = appOpKey(0, "com.example")

    @Test
    fun `same app in two groups is exclusive until the first op ends`() {
        val guard = PackageOpGuard()
        assertTrue(guard.tryBeginPackageOp(dir, app0))
        assertFalse(guard.tryBeginPackageOp(sharedDir, app0))
        assertFalse(guard.isBusy(sharedDir))
        assertTrue(guard.isAppBusy(app0))
        guard.endPackageOp(dir, app0)
        assertTrue(guard.tryBeginPackageOp(sharedDir, app0))
        guard.endPackageOp(sharedDir, app0)
        guard.assertIdle()
        assertFalse(guard.isAppBusy(app0))
    }

    @Test
    fun `same dir with another app key is still refused`() {
        val guard = PackageOpGuard()
        assertTrue(guard.tryBeginPackageOp(dir, app0))
        assertFalse(guard.tryBeginPackageOp(dir, appOpKey(10, "com.example")))
        assertFalse(guard.tryBeginPackageOp(dir))
        guard.endPackageOp(dir, app0)
        guard.assertIdle()
    }

    @Test
    fun `same package for another user does not conflict`() {
        val guard = PackageOpGuard()
        val app10 = appOpKey(10, "com.example")
        assertTrue(guard.tryBeginPackageOp(dir, app0))
        assertTrue(guard.tryBeginPackageOp(sharedDir, app10))
        guard.endPackageOp(sharedDir, app10)
        guard.endPackageOp(dir, app0)
        guard.assertIdle()
        assertFalse(guard.isAppBusy(app10))
    }

    @Test
    fun `withPackageOp returns busy when only the app key is taken`() = runBlocking {
        val guard = PackageOpGuard()
        assertTrue(guard.tryBeginPackageOp(sharedDir, app0))
        var ran = false
        assertEquals("busy", guard.withPackageOp(dir, busy = "busy", appKey = app0) { ran = true; "done" })
        assertFalse(ran)
        guard.endPackageOp(sharedDir, app0)
        assertEquals("done", guard.withPackageOp(dir, busy = "busy", appKey = app0) { "done" })
        guard.assertIdle()
    }

    @Test
    fun `refused app key does not leave the dir key behind`() {
        val guard = PackageOpGuard()
        assertTrue(guard.tryBeginPackageOp(sharedDir, app0))
        assertFalse(guard.tryBeginPackageOp(dir, app0))
        guard.endPackageOp(sharedDir, app0)
        assertFalse(guard.isBusy(dir))
        guard.assertIdle()
    }

    @Test
    fun `app key taken inside a batch is exclusive and released with the dir`() {
        val guard = PackageOpGuard()
        assertTrue(guard.tryBeginGlobalBatch())
        assertTrue(guard.tryBeginPackageOpWhileBatch(dir, app0))
        assertFalse(guard.tryBeginPackageOpWhileBatch(sharedDir, app0))
        guard.endPackageOp(dir, app0)
        guard.endGlobalBatch()
        guard.assertIdle()
        assertFalse(guard.isAppBusy(app0))
    }

    @Test
    fun `restore precondition requires the dir lock or the global batch`() {
        val guard = PackageOpGuard()
        assertThrows(IllegalStateException::class.java) { requirePackageOpHeld(guard, dir) }

        assertTrue(guard.tryBeginPackageOp(dir, app0))
        requirePackageOpHeld(guard, dir)
        assertThrows(IllegalStateException::class.java) { requirePackageOpHeld(guard, sharedDir) }
        guard.endPackageOp(dir, app0)

        assertTrue(guard.tryBeginGlobalBatch())
        requirePackageOpHeld(guard, dir)
        guard.endGlobalBatch()
        assertThrows(IllegalStateException::class.java) { requirePackageOpHeld(guard, dir) }
    }

    /** 验收：AS-05.1。子树挡住其下包目录和全局批，不挡住兄弟前缀。 */
    @Test
    fun `tree blocks packages underneath and the global batch but not a sibling prefix`() {
        val guard = PackageOpGuard()
        assertTrue(guard.tryBeginTree("/a/b"))
        assertFalse(guard.tryBeginPackageOp("/a/b/com.foo"))
        assertTrue(guard.tryBeginPackageOp("/a/bc"))
        guard.endPackageOp("/a/bc")
        assertFalse(guard.tryBeginGlobalBatch())
        assertTrue(guard.tryBeginTree("/a/bc"))
        guard.endTree("/a/bc")
        guard.endTree("/a/b")
        guard.assertIdle()
    }

    /** 验收：AS-05.1。包目录占用时子树取不到，也不残留登记。 */
    @Test
    fun `a held package refuses the covering tree without leaving it registered`() {
        val guard = PackageOpGuard()
        assertTrue(guard.tryBeginPackageOp("/a/b/com.foo"))
        assertFalse(guard.tryBeginTree("/a/b"))
        guard.endPackageOp("/a/b/com.foo")
        assertTrue(guard.tryBeginGlobalBatch())
        guard.endGlobalBatch()
        assertTrue(guard.tryBeginTree("/a/b"))
        guard.endTree("/a/b")
        guard.assertIdle()
    }

    /** 验收：AS-05.1。全局批进行中不能占子树。 */
    @Test
    fun `a global batch refuses a tree`() {
        val guard = PackageOpGuard()
        assertTrue(guard.tryBeginGlobalBatch())
        assertFalse(guard.tryBeginTree("/a/b"))
        guard.endGlobalBatch()
        assertTrue(guard.tryBeginTree("/a/b"))
        guard.endTree("/a/b")
        guard.assertIdle()
    }
}
