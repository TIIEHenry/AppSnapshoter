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

    /** 验收：AS-33.1。 */
    @Test fun `cache gid follows UserHandle getCacheAppGid`() {
        assertEquals(20372, cacheAppGid(10372))
        assertEquals(1020372, cacheAppGid(1010372))
        assertEquals(20000, cacheAppGid(10000))
        assertEquals(29999, cacheAppGid(19999))
        assertEquals(-1, cacheAppGid(1000))
        assertEquals(-1, cacheAppGid(9999))
        assertEquals(-1, cacheAppGid(20000))
        assertEquals(-1, cacheAppGid(-1))
    }

    /** 验收：AS-33.1。 */
    @Test fun `internal restore re-groups cache and code_cache only`() {
        assertEquals(
            listOf("/data/user/0/p/cache" to 20372, "/data/user/0/p/code_cache" to 20372),
            cacheDirOwnership(externalItem = false, uid = 10372, targetDir = "/data/user/0/p"),
        )
        assertEquals(
            listOf("/data/user_de/10/p/cache" to 1020372, "/data/user_de/10/p/code_cache" to 1020372),
            cacheDirOwnership(externalItem = false, uid = 1010372, targetDir = "/data/user_de/10/p"),
        )
    }

    /** 验收：AS-33.1。 */
    @Test fun `external items and non-application uids keep the tree group`() {
        assertEquals(emptyList<Pair<String, Int>>(),
            cacheDirOwnership(externalItem = true, uid = 10372, targetDir = "/data/media/0/Android/data/p"))
        assertEquals(emptyList<Pair<String, Int>>(),
            cacheDirOwnership(externalItem = false, uid = 1000, targetDir = "/data/user/0/android"))
    }
}
