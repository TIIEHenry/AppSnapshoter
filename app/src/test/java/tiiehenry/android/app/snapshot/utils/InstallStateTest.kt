package tiiehenry.android.app.snapshot.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallStateTest {

    /** 验收：AS-34.1。 */
    @Test fun `a failed query is unknown, not uninstalled`() {
        assertEquals(InstallState.INSTALLED, installStateOf { true })
        assertEquals(InstallState.NOT_INSTALLED, installStateOf { false })
        assertEquals(InstallState.UNKNOWN, installStateOf { throw IllegalStateException("Root service reconnecting") })
        assertEquals(InstallState.UNKNOWN, installStateOf { throw SecurityException("denied") })
    }

    /** 验收：AS-34.1。 */
    @Test fun `batch restore not-installed scope only takes confirmed absent apps`() {
        assertTrue(InstallState.INSTALLED.countsAsInstalledForRestoreScope)
        assertTrue(InstallState.UNKNOWN.countsAsInstalledForRestoreScope)
        assertFalse(InstallState.NOT_INSTALLED.countsAsInstalledForRestoreScope)
    }

    /** 验收：AS-34.2。 */
    @Test fun `grid click restores only when the app is confirmed absent`() {
        assertEquals(GridClickAction.LAUNCH, gridClickAction(InstallState.INSTALLED))
        assertEquals(GridClickAction.RESTORE_LATEST, gridClickAction(InstallState.NOT_INSTALLED))
        assertEquals(GridClickAction.REPORT_UNKNOWN, gridClickAction(InstallState.UNKNOWN))
    }
}
