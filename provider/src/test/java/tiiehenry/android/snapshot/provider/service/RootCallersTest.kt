package tiiehenry.android.snapshot.provider.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 验收：AS-13.3。 */
class RootCallersTest {
    private val appUid = 10123

    @Test fun `the app's own uid is allowed`() {
        assertTrue(RootCallers.isAllowed(appUid, appUid))
        RootCallers.require(appUid, appUid)
        assertTrue(RootCallers.isAllowed(1010123, 1010123))
    }

    @Test fun `every other uid is refused with a SecurityException`() {
        // root, system, shell, another app, the same app in another user
        listOf(0, 1000, 2000, 10124, 1010123).forEach { uid ->
            assertFalse(uid.toString(), RootCallers.isAllowed(uid, appUid))
            assertThrows(uid.toString(), SecurityException::class.java) { RootCallers.require(uid, appUid) }
        }
    }
}
