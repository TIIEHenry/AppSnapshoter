package tiiehenry.android.app.snapshot.utils
// 验收：AS-70.1。

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppDetailsRouteTest {

    @Test
    fun `current user stays on the current-user route even when that id is also a profile`() {
        assertEquals(AppDetailsRoute.CurrentUser, resolveAppDetailsRoute(0, 0, emptySet()))
        assertEquals(AppDetailsRoute.CurrentUser, resolveAppDetailsRoute(10, 10, setOf(0, 10)))
    }

    @Test
    fun `a different reachable profile uses the same-group route`() {
        assertEquals(
            AppDetailsRoute.SameGroupProfile,
            resolveAppDetailsRoute(10, 0, setOf(0, 10)),
        )
    }

    @Test
    fun `a user outside the profile list is unreachable`() {
        assertEquals(AppDetailsRoute.Unreachable, resolveAppDetailsRoute(11, 0, emptySet()))
        assertEquals(AppDetailsRoute.Unreachable, resolveAppDetailsRoute(12, 0, setOf(0, 10)))
    }

    @Test
    fun `uid and handle text map back to the user id`() {
        assertEquals(0, userIdFromUid(10_123))
        assertEquals(10, userIdFromUid(1_010_123))
        assertEquals(10, userIdFromHandleText("UserHandle{10}"))
        assertEquals(0, userIdFromHandleText("UserHandle{0}"))
        assertNull(userIdFromHandleText("UserHandle{}"))
        assertNull(userIdFromHandleText("not a handle"))
    }
}
