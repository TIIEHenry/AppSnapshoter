package tiiehenry.android.app.snapshot.archive.restore
// 验收：AS-17.3。

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    /** 验收：r06-2。 */
    @Test fun `private extra items are owned by the app uid`() {
        val prefs = "/data/data/com.example/shared_prefs"
        assertEquals(
            ExtraItemOwnership(prefs, 10123, "u:object_r:app_data_file:s0:c8"),
            resolveExtraItemOwnership(
                prefs, userId = 0, packageName = "com.example", uid = 10123,
                exists = { it == "/data/data/com.example" || it == "/data/data" },
                contextOf = { path ->
                    if (path != "/data/data/com.example") error(path)
                    "u:object_r:app_data_file:s0:c8"
                },
            ),
        )
        val de = "/data/user_de/0/com.example/x"
        assertEquals(
            ExtraItemOwnership(de, 10123, "u:object_r:app_data_file:s0:c9"),
            resolveExtraItemOwnership(
                de, userId = 0, packageName = "com.example", uid = 10123,
                exists = { it == de },
                contextOf = { path ->
                    if (path != de) error(path)
                    "u:object_r:app_data_file:s0:c9"
                },
            ),
        )
    }

    /** 验收：r06-2。 */
    @Test fun `existing extra target keeps its own label`() {
        val target = "/data/user/0/com.example/shared_prefs"
        assertEquals(
            ExtraItemOwnership(target, 10123, "u:object_r:app_data_file:s0:c123"),
            resolveExtraItemOwnership(
                target, userId = 0, packageName = "com.example", uid = 10123,
                exists = { true },
                contextOf = { path ->
                    if (path != target) error(path)
                    "u:object_r:app_data_file:s0:c123"
                },
            ),
        )
    }

    /** 验收：r06-2。 */
    @Test fun `missing intermediate starts at the highest new directory and takes the ancestor label`() {
        val target = "/data/user/0/com.example/files/sub/a"
        val files = "/data/user/0/com.example/files"
        assertEquals(
            ExtraItemOwnership("$files/sub", 10123, "u:object_r:app_data_file:s0:c512,c768"),
            resolveExtraItemOwnership(
                target, userId = 0, packageName = "com.example", uid = 10123,
                exists = {
                    it == files || it == "/data/user/0/com.example" || it == "/data/user/0"
                },
                contextOf = { path ->
                    if (path != files) error(path)
                    "u:object_r:app_data_file:s0:c512,c768"
                },
            ),
        )
    }

    /** 验收：r06-2。 */
    @Test fun `shared storage extra items are not reowned`() {
        listOf(
            "/storage/emulated/0/Download/x",
            "/data/media/0/Android/data/com.example/files",
            "/sdcard/Download/x",
            "/data/user/0/com.example",
        ).forEach { path ->
            assertNull(
                path,
                resolveExtraItemOwnership(
                    path, userId = 0, packageName = "com.example", uid = 10123,
                    exists = { error("exists $it") },
                    contextOf = { error("context $it") },
                ),
            )
        }
        assertNull(
            resolveExtraItemOwnership(
                "/data/data/com.example/shared_prefs",
                userId = 10, packageName = "com.example", uid = 10123,
                exists = { error("exists") },
                contextOf = { error("context") },
            ),
        )
    }

    /** 验收：r06-2。包目录还不存在时，改属主停在包目录，标签为空。 */
    @Test fun `missing package directory stays inside the package tree`() {
        val target = "/data/user/0/com.example/files/a"
        assertEquals(
            ExtraItemOwnership("/data/user/0/com.example", 10123, ""),
            resolveExtraItemOwnership(
                target, userId = 0, packageName = "com.example", uid = 10123,
                exists = { it == "/data/user/0" || it == "/data/user" || it == "/data" || it == "/" },
                contextOf = { error(it) },
            ),
        )
    }
}
