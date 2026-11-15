package tiiehenry.android.app.snapshot.main.launch
// 验收：AS-18.6。

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 验收：AS-18。已存顺序去掉不在组内的包，末尾按当前成员顺序追加新包。 */
class CustomSortOrderTest {
    @Test fun `saved order drops packages that left and appends new ones`() {
        assertEquals(
            listOf("a", "c", "b"),
            customSortOrder(listOf("a", "gone", "c"), listOf("c", "a", "b")),
        )
    }

    @Test fun `a package missing from the saved order is appended`() {
        assertEquals(listOf("a", "b"), customSortOrder(listOf("a"), listOf("b", "a")))
    }

    @Test fun `an empty saved order keeps the current member order`() {
        assertEquals(listOf("b", "a"), customSortOrder(emptyList(), listOf("b", "a")))
    }

    @Test fun `a dialog host is usable until its activity is finishing or destroyed`() {
        assertTrue(launchHostStillUsable(isActivity = false, finishing = true, destroyed = true))
        assertFalse(launchHostStillUsable(isActivity = true, finishing = true, destroyed = false))
        assertFalse(launchHostStillUsable(isActivity = true, finishing = false, destroyed = true))
        assertTrue(launchHostStillUsable(isActivity = true, finishing = false, destroyed = false))
    }
}
