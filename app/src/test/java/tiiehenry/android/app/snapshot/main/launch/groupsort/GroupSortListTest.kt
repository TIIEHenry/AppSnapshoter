package tiiehenry.android.app.snapshot.main.launch.groupsort

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.app.snapshot.group.ArchiveRoot

class GroupSortListTest {

    private val setA = root(ArchiveRoot.Set("A"), expandable = true)
    private val groupX = root(ArchiveRoot.Group("x"))
    private val groupY = root(ArchiveRoot.Group("y"))
    private val membersA = listOf(member("A", "a1"), member("A", "a2"), member("A", "a3"))

    private val collapsed = listOf(setA, groupX, groupY)

    @Test
    fun `top level moves freely while every set is collapsed`() {
        assertTrue(GroupSortList.canDrag(collapsed, 0))
        val moved = GroupSortList.move(collapsed, 0, 2)
        assertEquals(listOf(groupX, groupY, setA), moved)
    }

    @Test
    fun `move takes and inserts instead of swapping the two ends`() {
        val moved = GroupSortList.move(collapsed, 2, 0)
        assertEquals(listOf(ArchiveRoot.Group("y"), ArchiveRoot.Set("A"), ArchiveRoot.Group("x")), GroupSortList.roots(moved))
    }

    @Test
    fun `top level rows cannot be dragged while a set is expanded`() {
        val expanded = GroupSortList.expand(collapsed, "A", membersA)
        assertFalse(GroupSortList.canDrag(expanded, 0))
        assertFalse(GroupSortList.canDrag(expanded, 4))
        assertFalse(GroupSortList.canMove(expanded, 0, 4))
        assertFalse(GroupSortList.canMove(expanded, 4, 5))
        assertSame(expanded, GroupSortList.move(expanded, 4, 5))
    }

    @Test
    fun `members move only within their own set`() {
        val setB = root(ArchiveRoot.Set("B"), expandable = true)
        val start = listOf(setA, setB)
        val expanded = GroupSortList.expand(
            GroupSortList.expand(start, "A", membersA),
            "B",
            listOf(member("B", "b1")),
        )
        assertTrue(GroupSortList.canDrag(expanded, 1))
        assertFalse(GroupSortList.canMove(expanded, 3, 5))
        assertFalse(GroupSortList.canMove(expanded, 1, 0))

        val moved = GroupSortList.move(expanded, 1, 3)
        assertEquals(listOf("a2", "a3", "a1"), GroupSortList.memberOrder(moved, "A"))
        assertMembersFollowTheirRoot(moved)
    }

    @Test
    fun `expand then collapse keeps roots and member rows attached`() {
        val reordered = GroupSortList.move(collapsed, 0, 2)
        val expanded = GroupSortList.expand(reordered, "A", membersA)
        assertEquals(setA.copy(expanded = true), expanded[2])
        assertEquals(membersA, expanded.subList(3, 6))
        assertMembersFollowTheirRoot(expanded)

        val back = GroupSortList.collapse(expanded, "A")
        assertEquals(reordered, back)
    }

    @Test
    fun `collapse finds the set by identity after rows before it were removed`() {
        val stray = listOf(member("A", "a1"), setA.copy(expanded = true), groupX)
        val back = GroupSortList.collapse(stray, "A")
        assertEquals(listOf(setA, groupX), back)
    }

    @Test
    fun `roots for saving are unchanged by expand and member moves`() {
        val expanded = GroupSortList.expand(collapsed, "A", membersA)
        val moved = GroupSortList.move(expanded, 3, 1)
        assertEquals(GroupSortList.roots(collapsed), GroupSortList.roots(moved))
    }

    private fun assertMembersFollowTheirRoot(items: List<SortableItem>) {
        var currentSet: String? = null
        for (row in items) {
            when (row) {
                is SortableItem.Root ->
                    currentSet = (row.root as? ArchiveRoot.Set)?.takeIf { row.expanded }?.setId
                is SortableItem.Member -> assertEquals(currentSet, row.setId)
            }
        }
    }

    private fun root(root: ArchiveRoot, expandable: Boolean = false) =
        SortableItem.Root(root = root, label = root.encode(), expandable = expandable, expanded = false)

    private fun member(setId: String, basename: String) =
        SortableItem.Member(setId = setId, basename = basename, label = basename)
}
