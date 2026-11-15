package tiiehenry.android.app.snapshot.repository
// 验收：AS-05.4。

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import tiiehenry.android.app.snapshot.group.PackageOpGuard

class GroupRemovalTest {
    @Test
    fun `delete uses original group directory before clearing its registration`() {
        val defaultRoot = "/storage/emulated/0/Android/snapshot"
        val originalPath = "$defaultRoot/group1"
        var registeredPath: String? = originalPath
        val directories = mutableSetOf(defaultRoot, originalPath, "$defaultRoot/group2")
        val deletedPaths = mutableListOf<String>()

        val removed = removeRegisteredGroup(
            path = registeredPath ?: defaultRoot,
            deleteFiles = true,
            globalRoot = defaultRoot,
            delete = { path ->
                assertEquals(originalPath, registeredPath)
                deletedPaths += path
                directories.remove(path)
            },
            unregister = { registeredPath = null },
        )

        assertTrue(removed)
        assertNull(registeredPath)
        assertEquals(listOf(originalPath), deletedPaths)
        assertEquals(setOf(defaultRoot, "$defaultRoot/group2"), directories)
    }

    @Test
    fun `failed deletion keeps group registration and configuration`() {
        var registered = true
        val config = mutableMapOf("rootPath" to "/backups/group", "isCollapsed" to "true")

        val removed = removeRegisteredGroup(
            path = config.getValue("rootPath"),
            deleteFiles = true,
            globalRoot = "/backups",
            delete = { false },
            unregister = {
                registered = false
                config.clear()
            },
        )

        assertFalse(removed)
        assertTrue(registered)
        assertEquals("/backups/group", config["rootPath"])
        assertEquals("true", config["isCollapsed"])
    }

    @Test
    fun `throwing deletion leaves registration available for retry`() {
        var registered = true
        val result = runCatching {
            removeRegisteredGroup(
                path = "/backups/group",
                deleteFiles = true,
                globalRoot = "/backups",
                delete = { error("storage disconnected") },
                unregister = { registered = false },
            )
        }

        assertTrue(result.isFailure)
        assertTrue(registered)
    }

    @Test
    fun `configuration-only removal never accesses files`() {
        var registered = true
        assertTrue(removeRegisteredGroup(
            path = "/backups/group",
            deleteFiles = false,
            globalRoot = "/backups",
            delete = { error("configuration-only removal must not delete storage") },
            unregister = { registered = false },
        ))
        assertFalse(registered)
    }

    @Test
    fun `unconfirmed deletion of a missing directory retains registration`() {
        var registered = true
        assertFalse(removeRegisteredGroup(
            path = "/backups/missing",
            deleteFiles = true,
            globalRoot = "/backups",
            delete = { false },
            unregister = { registered = false },
        ))
        assertTrue(registered)
    }

    /** 验收：AS-65.1。不安全路径不调用删除，登记保留。 */
    @Test
    fun `unsafe deletion target does not delete and keeps registration`() {
        val root = "/storage/emulated/0/Android/snapshot"
        var registered = true
        var deleted = 0
        assertFalse(removeRegisteredGroup(
            path = "$root/..",
            deleteFiles = true,
            globalRoot = root,
            delete = { deleted++; true },
            unregister = { registered = false },
        ))
        assertEquals(0, deleted)
        assertTrue(registered)
    }

    /** 验收：AS-65.1。 */
    @Test
    fun `isSafeDeletionTarget rejects the global root its parents and synonyms`() {
        val root = "/storage/emulated/0/Android/snapshot"
        assertFalse(isSafeDeletionTarget(root, root))
        assertFalse(isSafeDeletionTarget("$root/", root))
        assertFalse(isSafeDeletionTarget("$root/../snapshot", root))
        assertFalse(isSafeDeletionTarget("/storage/emulated/0/Android", root))
        assertFalse(isSafeDeletionTarget("/", root))
        assertTrue(isSafeDeletionTarget("$root/group1", root))
        assertTrue(isSafeDeletionTarget("$root/group1/", root))
    }

    /** 验收：AS-65.1。未登记或没有存储路径时解析为空。 */
    @Test
    fun `registered ids are empty when missing from the table or the set has no stored path`() {
        assertNull(registeredGroupId("g", emptyList(), listOf("g")))
        assertNull(registeredGroupId("g", listOf("g"), emptyList()))
        assertEquals("g", registeredGroupId("g", listOf("g"), listOf("g")))
        assertNull(registeredSetId("s", listOf("s"), listOf("s"), hasStoredRootPath = false))
        assertNull(registeredSetId("s", emptyList(), listOf("s"), hasStoredRootPath = true))
        assertEquals("s", registeredSetId("s", listOf("s"), listOf("s"), hasStoredRootPath = true))
    }

    /** 验收：AS-05.1。子树取不到时删除回调不执行，结果为忙。 */
    @Test
    fun `tree busy skips deletion and keeps registration`() = runBlocking {
        val guard = PackageOpGuard()
        val root = "/storage/emulated/0/Android/snapshot/group1"
        assertTrue(guard.tryBeginPackageOp("$root/com.foo"))
        var deleted = 0
        var registered = true
        val outcome = guardedTreeDeletion(
            guard = guard,
            rootDir = root,
            enabled = true,
            busy = DeleteOutcome.Busy,
        ) {
            deleted++
            registered = false
            DeleteOutcome.Success
        }
        assertEquals(DeleteOutcome.Busy, outcome)
        assertEquals(0, deleted)
        assertTrue(registered)
        guard.endPackageOp("$root/com.foo")
        assertTrue(guard.tryBeginTree(root))
        guard.endTree(root)
    }

    /** 验收：AS-05.1。删除抛异常后子树已释放。 */
    @Test
    fun `throwing deletion releases the tree`() = runBlocking {
        val guard = PackageOpGuard()
        val root = "/storage/emulated/0/Android/snapshot/group1"
        val thrown = runCatching {
            guardedTreeDeletion(guard, root, enabled = true, busy = DeleteOutcome.Busy) {
                error("disk")
            }
        }.exceptionOrNull()
        assertEquals("disk", thrown?.message)
        assertTrue(guard.tryBeginPackageOp("$root/com.foo"))
        guard.endPackageOp("$root/com.foo")
    }
}
