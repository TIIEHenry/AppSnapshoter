package tiiehenry.android.app.snapshot.main.launch.group

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 验收：AS-19.1。 */
class PendingUserSelectionTest {
    private val users = listOf(0, 10, 999)

    @Test
    fun `directory imported before users load is selected when they arrive`() {
        val selection = PendingUserSelection(initialUserId = 0)
        assertNull(selection.onImported(10))
        assertEquals(1, selection.onUsersLoaded(users))
        assertEquals(10, selection.resolve(1))
    }

    @Test
    fun `directory imported after users load is selected immediately`() {
        val selection = PendingUserSelection(initialUserId = 0)
        assertEquals(0, selection.onUsersLoaded(users))
        assertEquals(2, selection.onImported(999))
    }

    @Test
    fun `import recorded while adding a set survives switching back to adding a group`() {
        val selection = PendingUserSelection()
        assertNull(selection.onImported(10))
        assertEquals(1, selection.onUsersLoaded(users))
        assertEquals(10, selection.resolve(1))
    }

    @Test
    fun `existing group user is selected when users load late`() {
        val selection = PendingUserSelection(initialUserId = 10)
        assertEquals(1, selection.onUsersLoaded(users))
    }

    @Test
    fun `unknown user is appended and resolve maps the extra row back to that id`() {
        val selection = PendingUserSelection()
        assertNull(selection.onImported(42))
        assertEquals(42, selection.resolve(-1))
        assertEquals(3, selection.onUsersLoaded(users))
        assertEquals(listOf(0, 10, 999, 42), selection.candidateIds)
        assertEquals(42, selection.resolve(3))
        assertEquals(0, selection.resolve(0))
        assertNull(PendingUserSelection().resolve(-1))
    }

    @Test
    fun `import after the list loads appends a user missing on this device`() {
        val selection = PendingUserSelection(initialUserId = 0)
        assertEquals(0, selection.onUsersLoaded(users))
        assertEquals(3, selection.onImported(42))
        assertEquals(listOf(0, 10, 999, 42), selection.candidateIds)
        assertEquals(42, selection.resolve(3))
    }

    @Test
    fun `importing a known user drops the placeholder`() {
        val selection = PendingUserSelection()
        selection.onUsersLoaded(users)
        assertEquals(3, selection.onImported(42))
        assertEquals(2, selection.onImported(999))
        assertEquals(users, selection.candidateIds)
        assertEquals(999, selection.resolve(2))
    }
}
