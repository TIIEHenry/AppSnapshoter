package tiiehenry.android.snapshot.provider.filesystem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.security.MessageDigest
import kotlin.random.Random

/** 验收：AS-07.5、AS-25.6。 */
class FileMd5Test {
    private class CountingInput(bytes: ByteArray) : FilterInputStream(ByteArrayInputStream(bytes)) {
        var consumed = 0L
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            super.read(b, off, len).also { if (it > 0) consumed += it }
    }

    @Test fun `digest is lowercase hex md5`() {
        assertEquals("900150983cd24fb0d6963f7d28e17f72", FileMd5.of(ByteArrayInputStream("abc".toByteArray())) { false })
        val big = Random(7).nextBytes(3 * (1 shl 20) + 17)
        val expected = MessageDigest.getInstance("MD5").digest(big).joinToString("") { "%02x".format(it) }
        assertEquals(expected, FileMd5.of(ByteArrayInputStream(big)) { false })
    }

    @Test fun `a cancel before the first chunk reads nothing`() {
        val input = CountingInput(ByteArray(1 shl 20))
        assertThrows(Md5CancelledException::class.java) { FileMd5.of(input) { true } }
        assertEquals(0L, input.consumed)
    }

    @Test fun `a cancel part way stops at the next chunk`() {
        val size = 8 * (1 shl 20)
        val input = CountingInput(ByteArray(size))
        var checks = 0
        assertThrows(Md5CancelledException::class.java) { FileMd5.of(input) { ++checks > 2 } }
        assertTrue("read ${input.consumed} of $size", input.consumed <= 2L * (1 shl 20))
    }
}
