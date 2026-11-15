package tiiehenry.android.app.snapshot.main.launch

import org.junit.Assert.assertEquals
import org.junit.Test
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.archive.manage.ArchiveMutation
import tiiehenry.android.app.snapshot.archive.manage.succeeded

/** 验收：AS-05.1。 */
class ArchiveMutationUiTest {

    private val success = R.string.group_archive_deleted_success
    private val busy = R.string.package_operation_busy

    @Test
    fun `busy dir prompts the busy message and does not refresh`() {
        assertEquals(
            ArchiveMutationUi(refreshGrid = false, messageRes = busy),
            archiveMutationUi(ArchiveMutation.Busy, success, busy),
        )
        assertEquals(false, ArchiveMutation.Busy.succeeded)
    }

    @Test
    fun `filesystem failure still reports delete failed`() {
        assertEquals(
            ArchiveMutationUi(refreshGrid = false, messageRes = R.string.group_delete_failed),
            archiveMutationUi(ArchiveMutation.Done(false), success, busy),
        )
    }

    @Test
    fun `success refreshes and shows the caller's success message`() {
        assertEquals(
            ArchiveMutationUi(refreshGrid = true, messageRes = success),
            archiveMutationUi(ArchiveMutation.Done(true), success, busy),
        )
        assertEquals(true, ArchiveMutation.Done(true).succeeded)
    }

    /** 验收：AS-41.2。 */
    @Test
    fun `a snapshot locked on disk is kept and the row is not refreshed`() {
        assertEquals(
            ArchiveMutationUi(refreshGrid = false, messageRes = R.string.archive_delete_locked),
            archiveMutationUi(ArchiveMutation.Locked, success, busy),
        )
        assertEquals(false, ArchiveMutation.Locked.succeeded)
    }

    /** 验收：AS-51.1。有实例时不刷新网格，只提示先删实例。 */
    @Test
    fun `instances block complete deletion without refreshing the grid`() {
        assertEquals(
            ArchiveMutationUi(refreshGrid = false, messageRes = R.string.archive_delete_all_has_instances),
            archiveMutationUi(ArchiveMutation.HasInstances, success, busy),
        )
        assertEquals(false, ArchiveMutation.HasInstances.succeeded)
    }
}
