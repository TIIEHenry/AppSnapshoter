package tiiehenry.android.app.snapshot.group

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** 验收：AS-18.4。 */
class ArchiveRootTest {

    @Test
    fun `blank ids and ids with commas are rejected at construction`() {
        assertThrows(IllegalArgumentException::class.java) { ArchiveRoot.Set("") }
        assertThrows(IllegalArgumentException::class.java) { ArchiveRoot.Set("   ") }
        assertThrows(IllegalArgumentException::class.java) { ArchiveRoot.Group("a,b") }
    }

    @Test
    fun `decode returns null instead of throwing for invalid tokens`() {
        assertNull(ArchiveRoot.decode("s:"))
        assertNull(ArchiveRoot.decode("g: "))
        assertNull(ArchiveRoot.decode("x:abc"))
        assertNull(ArchiveRoot.decode("g"))
        assertEquals(ArchiveRoot.Group("abc1234"), ArchiveRoot.decode("g:abc1234"))
    }

    @Test
    fun `encoded list round trips valid ids`() {
        val roots = listOf(ArchiveRoot.Set("s1"), ArchiveRoot.Group("g1"))
        assertEquals(roots, ArchiveRoot.decodeList(ArchiveRoot.encodeList(roots)))
        assertEquals(listOf(ArchiveRoot.Group("g1")), ArchiveRoot.decodeList("s:, g:g1,,g: "))
    }
}
