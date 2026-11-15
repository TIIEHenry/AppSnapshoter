package tiiehenry.android.app.snapshot.repository
// 验收：AS-05.4。

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.app.snapshot.group.ArchiveRoot
import tiiehenry.android.app.snapshot.group.PackageOpGuard

class GroupSetDeletionTest {

    private val globalRoot = "/storage/emulated/0/Android/snapshot"
    private val setPath = "$globalRoot/alpha"

    @Test
    fun `delete files false keeps registration and reports failure`() {
        val groups = mutableListOf("m1", "other")
        val roots = mutableListOf<ArchiveRoot>(ArchiveRoot.Set("s"), ArchiveRoot.Group("other"))

        val plan = planGroupSetDeletion(
            mode = AppDataRepository.DeleteGroupSetMode.DELETE_FILES,
            setId = "s",
            memberIds = listOf("m1"),
            groups = groups,
            archiveRoots = roots,
            setPath = setPath,
            globalRoot = globalRoot,
            deleteSetDirectory = { false },
        )

        assertFalse(plan.success)
        assertSame(groups, plan.groups)
        assertSame(roots, plan.archiveRoots)
        assertTrue(plan.clearMemberIds.isEmpty())
        assertFalse(plan.clearSetLocal)
        assertEquals(listOf("m1", "other"), groups)
        assertEquals(listOf(ArchiveRoot.Set("s"), ArchiveRoot.Group("other")), roots)
    }

    @Test
    fun `delete files throw keeps registration and reports failure`() {
        val groups = mutableListOf("m1", "other")
        val roots = mutableListOf<ArchiveRoot>(ArchiveRoot.Set("s"), ArchiveRoot.Group("other"))

        val callbackSuccess = runCatching {
            planGroupSetDeletion(
                mode = AppDataRepository.DeleteGroupSetMode.DELETE_FILES,
                setId = "s",
                memberIds = listOf("m1"),
                groups = groups,
                archiveRoots = roots,
                setPath = setPath,
                globalRoot = globalRoot,
                deleteSetDirectory = { error("disk") },
            )
        }.fold(onSuccess = { it.success }, onFailure = { false })

        assertFalse(callbackSuccess)
        assertEquals(listOf("m1", "other"), groups)
        assertEquals(listOf(ArchiveRoot.Set("s"), ArchiveRoot.Group("other")), roots)
    }

    @Test
    fun `delete files true unregisters members and reports success`() {
        val groups = mutableListOf("m1", "other")
        val roots = mutableListOf<ArchiveRoot>(ArchiveRoot.Set("s"), ArchiveRoot.Group("other"))
        var deleted = false

        val plan = planGroupSetDeletion(
            mode = AppDataRepository.DeleteGroupSetMode.DELETE_FILES,
            setId = "s",
            memberIds = listOf("m1"),
            groups = groups,
            archiveRoots = roots,
            setPath = setPath,
            globalRoot = globalRoot,
            deleteSetDirectory = {
                deleted = true
                true
            },
        )

        assertTrue(deleted)
        assertTrue(plan.success)
        assertTrue(plan.clearSetLocal)
        assertEquals(listOf("other"), plan.groups)
        assertEquals(listOf("m1"), plan.clearMemberIds)
        assertEquals(listOf(ArchiveRoot.Group("other")), plan.archiveRoots)
        assertEquals(listOf("m1", "other"), groups)
        assertEquals(listOf(ArchiveRoot.Set("s"), ArchiveRoot.Group("other")), roots)
    }

    @Test
    fun `set and groups does not delete and still unregisters members`() {
        var deleted = false

        val plan = planGroupSetDeletion(
            mode = AppDataRepository.DeleteGroupSetMode.SET_AND_GROUPS,
            setId = "s",
            memberIds = listOf("m1"),
            groups = listOf("m1", "other"),
            archiveRoots = listOf(ArchiveRoot.Set("s"), ArchiveRoot.Group("other")),
            setPath = setPath,
            globalRoot = globalRoot,
            deleteSetDirectory = {
                deleted = true
                true
            },
        )

        assertFalse(deleted)
        assertTrue(plan.success)
        assertEquals(listOf("other"), plan.groups)
        assertEquals(listOf("m1"), plan.clearMemberIds)
        assertEquals(listOf(ArchiveRoot.Group("other")), plan.archiveRoots)
    }

    /** 验收：AS-65.1。分组集路径是全局根时不删除文件，登记不变。 */
    @Test
    fun `deleting files at the global root does not touch storage or registration`() {
        var deleted = 0
        val groups = listOf("g1")
        val roots = listOf(ArchiveRoot.Set("s1"), ArchiveRoot.Group("g1"))
        val plan = planGroupSetDeletion(
            mode = AppDataRepository.DeleteGroupSetMode.DELETE_FILES,
            setId = "s1",
            memberIds = listOf("g1"),
            groups = groups,
            archiveRoots = roots,
            setPath = globalRoot,
            globalRoot = globalRoot,
            deleteSetDirectory = { deleted++; true },
        )
        assertFalse(plan.success)
        assertEquals(0, deleted)
        assertEquals(groups, plan.groups)
        assertEquals(roots, plan.archiveRoots)
        assertTrue(plan.clearMemberIds.isEmpty())
        assertFalse(plan.clearSetLocal)
    }

    /** 验收：AS-05.1。子树取不到时不执行删除计划。 */
    @Test
    fun `tree busy does not plan a file deletion`() = runBlocking {
        val guard = PackageOpGuard()
        assertTrue(guard.tryBeginPackageOp("$setPath/com.foo"))
        var deleted = 0
        val outcome = guardedTreeDeletion(
            guard = guard,
            rootDir = setPath,
            enabled = true,
            busy = DeleteOutcome.Busy,
        ) {
            deleted++
            DeleteOutcome.Success
        }
        assertEquals(DeleteOutcome.Busy, outcome)
        assertEquals(0, deleted)
        guard.endPackageOp("$setPath/com.foo")
        assertTrue(guard.tryBeginTree(setPath))
        guard.endTree(setPath)
    }
}
