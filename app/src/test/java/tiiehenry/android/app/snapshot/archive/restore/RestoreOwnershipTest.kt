package tiiehenry.android.app.snapshot.archive.restore

import org.junit.Assert.assertEquals
import org.junit.Test

/** 验收：r03-3、AS-17.1。 */
class RestoreOwnershipTest {
    private val parentOnly = { error("target must not be read") }

    @Test fun `existing external target keeps its own group and label`() {
        val o = resolveRestoreOwnership(
            externalItem = true, uid = 10123, targetExists = true,
            targetGid = { 1078 }, parentGid = { error("parent") },
            targetContext = { "u:object_r:media_rw_data_file:s0" }, parentContext = { error("parent") },
        )
        assertEquals(RestoreOwnership(1078, "u:object_r:media_rw_data_file:s0"), o)
    }

    @Test fun `missing external target takes group and label from its parent`() {
        val o = resolveRestoreOwnership(
            externalItem = true, uid = 10123, targetExists = false,
            targetGid = parentOnly, parentGid = { 1079 },
            targetContext = parentOnly, parentContext = { "u:object_r:media_rw_data_file:s0" },
        )
        assertEquals(RestoreOwnership(1079, "u:object_r:media_rw_data_file:s0"), o)
    }

    @Test fun `internal target uses the app uid and never the parent's system label`() {
        val existing = resolveRestoreOwnership(
            externalItem = false, uid = 10123, targetExists = true,
            targetGid = { error("gid") }, parentGid = { error("gid") },
            targetContext = { "u:object_r:app_data_file:s0:c123" }, parentContext = { error("parent") },
        )
        assertEquals(RestoreOwnership(10123, "u:object_r:app_data_file:s0:c123"), existing)
        val missing = resolveRestoreOwnership(
            externalItem = false, uid = 10123, targetExists = false,
            targetGid = { error("gid") }, parentGid = { error("gid") },
            targetContext = parentOnly, parentContext = { error("parent") },
        )
        assertEquals(RestoreOwnership(10123, ""), missing)
    }
}
