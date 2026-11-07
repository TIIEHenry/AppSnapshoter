package tiiehenry.android.app.snapshot.main.apps

import org.junit.Assert.assertEquals
import org.junit.Test
import tiiehenry.android.app.snapshot.group.ArchiveRoot
import tiiehenry.android.app.snapshot.main.apps.AppsListComponent.IgnoredAppsMode
import tiiehenry.android.app.snapshot.repository.ArchiveListProjector

/** 验收：AS-23.1（忽略模式的用例）。 */
class AppsListFilterTest {

    private val apps = listOf("a@0", "b@0", "a@10")

    @Test fun `apps tab hides ignored apps per user`() {
        val visible = visibleAfterIgnore(apps, setOf("a@0"), IgnoredAppsMode.HIDE_IGNORED) { it }
        assertEquals(listOf("b@0", "a@10"), visible)
    }

    @Test fun `apps tab shows everything when the ignore list cannot be read`() {
        val visible = visibleAfterIgnore(apps, null, IgnoredAppsMode.HIDE_IGNORED) { it }
        assertEquals(apps, visible)
    }

    @Test fun `ignore picker offers nothing when the ignore list cannot be read`() {
        val visible = visibleAfterIgnore(apps, null, IgnoredAppsMode.PICK_FOR_IGNORE) { it }
        assertEquals(emptyList<String>(), visible)
    }

    @Test fun `ignore picker hides already ignored apps`() {
        val visible = visibleAfterIgnore(apps, setOf("b@0"), IgnoredAppsMode.PICK_FOR_IGNORE) { it }
        assertEquals(listOf("a@0", "a@10"), visible)
    }

    @Test fun `show all ignores the ignore list`() {
        val visible = visibleAfterIgnore(apps, setOf("a@0"), IgnoredAppsMode.SHOW_ALL) { it }
        assertEquals(apps, visible)
    }

    @Test fun `tag refresh keeps selections whose group still exists`() {
        val kept = keptTagSelection(
            selected = setOf("group_g1", "group_gone", "xposed"),
            availableTagIds = listOf("xposed", "group_g1", "group_g2"),
        )
        assertEquals(setOf("group_g1", "xposed"), kept)
    }

    @Test fun `join candidates include groups inside collapsed sets in archive order`() {
        val sets = listOf(
            ArchiveListProjector.SetSnap("sa", isCollapsed = true, groupOrder = listOf("play", "work")),
            ArchiveListProjector.SetSnap("sb", isCollapsed = false, groupOrder = emptyList()),
        )
        val groups = listOf(
            ArchiveListProjector.GroupSnap("g1", "/sets/A/work"),
            ArchiveListProjector.GroupSnap("g2", "/sets/A/play"),
            ArchiveListProjector.GroupSnap("g3", "/alone"),
            ArchiveListProjector.GroupSnap("g4", "/sets/B/x"),
        )
        val order = joinCandidateOrder(
            roots = listOf(ArchiveRoot.Group("g3"), ArchiveRoot.Set("sa"), ArchiveRoot.Set("sb")),
            sets = sets,
            setPaths = mapOf("sa" to "/sets/A", "sb" to "/sets/B"),
            groups = groups,
        )
        assertEquals(
            listOf("g3" to null, "g2" to "sa", "g1" to "sa", "g4" to "sb"),
            order,
        )
    }

    @Test fun `join candidates are empty when every set is empty`() {
        val order = joinCandidateOrder(
            roots = listOf(ArchiveRoot.Set("sa")),
            sets = listOf(ArchiveListProjector.SetSnap("sa", isCollapsed = true, groupOrder = emptyList())),
            setPaths = mapOf("sa" to "/sets/A"),
            groups = emptyList(),
        )
        assertEquals(emptyList<Pair<String, String?>>(), order)
    }
}
