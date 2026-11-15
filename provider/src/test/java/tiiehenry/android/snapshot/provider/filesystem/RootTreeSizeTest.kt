package tiiehenry.android.snapshot.provider.filesystem
// 验收：AS-43.1。

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class RootTreeSizeTest {
    @Test fun `an IOException keeps its path and errno as an IllegalStateException`() {
        val error = assertThrows(IllegalStateException::class.java) {
            rootTreeSize("/x") {
                throw IOException("Failed to calculate tree size for '/x', errno=13")
            }
        }
        assertEquals("Failed to calculate tree size for '/x', errno=13", error.message)
    }

    @Test fun `a successful measurement is returned unchanged`() {
        var seen: String? = null
        val size = rootTreeSize("/data/user/0/pkg") { path ->
            seen = path
            5L
        }
        assertEquals(5L, size)
        assertEquals("/data/user/0/pkg", seen)
    }
}
