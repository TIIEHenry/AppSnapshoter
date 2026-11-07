package tiiehenry.android.app.snapshot.archive.restore

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.group.PackageOpGuard
import tiiehenry.android.app.snapshot.group.appOpKey

/** 验收：AS-05.1。 */
class SingleRestoreGuardTest {

    private val dir = "/sdcard/Snapshot/exclusive/com.example"
    private val otherGroupDir = "/sdcard/Snapshot/shared/com.example"
    private val app = appOpKey(0, "com.example")

    private suspend fun attempt(guard: PackageOpGuard, packageDir: String = dir): Pair<Boolean, Int?> {
        var restored = false
        var busyMessage: Int? = null
        restoreUnderPackageOp(
            guard, packageDir, app,
            restore = {
                assertTrue(guard.isBusy(packageDir))
                assertTrue(guard.isAppBusy(app))
                restored = true
            },
            onBusy = { busyMessage = it },
        )
        return restored to busyMessage
    }

    @Test
    fun `free guard restores and releases both keys`() = runBlocking {
        val guard = PackageOpGuard()
        assertEquals(true to null, attempt(guard))
        assertFalse(guard.isBusy())
        assertFalse(guard.isAppBusy(app))
    }

    @Test
    fun `held dir skips the restore and reports a single app op`() = runBlocking {
        val guard = PackageOpGuard()
        assertTrue(guard.tryBeginPackageOp(dir))
        assertEquals(false to R.string.package_operation_busy, attempt(guard))
        guard.endPackageOp(dir)
        assertFalse(guard.isBusy())
    }

    @Test
    fun `same app held from another group skips the restore`() = runBlocking {
        val guard = PackageOpGuard()
        assertTrue(guard.tryBeginPackageOp(otherGroupDir, app))
        assertEquals(false to R.string.package_operation_busy, attempt(guard))
        assertFalse(guard.isBusy(dir))
        guard.endPackageOp(otherGroupDir, app)
        assertEquals(true to null, attempt(guard))
    }

    @Test
    fun `global batch skips the restore and reports the batch`() = runBlocking {
        val guard = PackageOpGuard()
        assertTrue(guard.tryBeginGlobalBatch())
        assertEquals(false to R.string.batch_operation_in_progress, attempt(guard))
        guard.endGlobalBatch()
        assertFalse(guard.isBusy())
    }

    @Test
    fun `failing restore propagates and releases both keys`() = runBlocking {
        val guard = PackageOpGuard()
        var busyCalled = false
        val thrown = runCatching {
            restoreUnderPackageOp(
                guard, dir, app,
                restore = { error("restore failed") },
                onBusy = { busyCalled = true },
            )
        }.exceptionOrNull()
        assertEquals("restore failed", thrown?.message)
        assertFalse(busyCalled)
        assertFalse(guard.isBusy(dir))
        assertFalse(guard.isAppBusy(app))
    }
}
