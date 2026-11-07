package tiiehenry.android.snapshot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UserInfoHideTest {

    @Test fun `equal users find the same map entry`() {
        val apps = mapOf(UserInfoHide(0, "Owner") to listOf("a"))

        assertEquals(listOf("a"), apps[UserInfoHide(0, "Owner")])
        assertEquals(UserInfoHide(10, null).hashCode(), UserInfoHide(10, null).hashCode())
        assertNotEquals(UserInfoHide(0, "Owner"), UserInfoHide(10, "Owner"))
    }

    @Test fun `toString shows the fields`() {
        assertTrue(UserInfoHide(10, "Work").toString().contains("id=10"))
    }
}
