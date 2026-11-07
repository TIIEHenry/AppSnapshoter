package tiiehenry.android.snapshot.provider.appmanager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** 验收：AS-10.1。 */
class InstalledPackagesForUserTest {

    @Test fun `flags and user are forwarded and only that user is queried`() {
        val calls = mutableListOf<Pair<Int, Int>>()
        val names = installedPackagesForUser(0x40, 10, "self") { flags, userId ->
            calls += flags to userId
            listOf("a", "b")
        }
        assertEquals(listOf("a", "b"), names)
        assertEquals(listOf(0x40 to 10), calls)
    }

    @Test fun `one query per user call`() {
        val queried = mutableListOf<Int>()
        for (user in listOf(0, 10, 11)) {
            installedPackagesForUser(0, user, "self") { _, userId ->
                queried += userId
                emptyList()
            }
        }
        assertEquals(listOf(0, 10, 11), queried)
    }

    @Test fun `the app itself is left out`() {
        val names = installedPackagesForUser(0, 0, "self") { _, _ -> listOf("a", "self", "b") }
        assertEquals(listOf("a", "b"), names)
    }

    @Test fun `the result does not alias the list from the service`() {
        val fromService = mutableListOf("a", "b")
        val names = installedPackagesForUser(0, 0, "self") { _, _ -> fromService }
        fromService.clear()
        assertEquals(listOf("a", "b"), names)
    }

    @Test fun `a missing reply fails instead of reading as no apps`() {
        assertThrows(IllegalStateException::class.java) {
            installedPackagesForUser(0, 0, "self") { _, _ -> null }
        }
    }
}
