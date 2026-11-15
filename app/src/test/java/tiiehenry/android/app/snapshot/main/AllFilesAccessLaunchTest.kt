package tiiehenry.android.app.snapshot.main
// 验收：AS-73.1。

import android.content.ActivityNotFoundException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class AllFilesAccessLaunchTest {
    @Test
    fun `first success attempts only once`() {
        val seen = mutableListOf<String>()
        val result = firstSuccessfulLaunch(listOf("a", "b", "c")) { seen += it }
        assertEquals("a", result)
        assertEquals(listOf("a"), seen)
    }

    @Test
    fun `activity not found falls through to the next attempt`() {
        val seen = mutableListOf<String>()
        val result = firstSuccessfulLaunch(listOf("a", "b")) { item ->
            seen += item
            if (item == "a") throw activityNotFound()
        }
        assertEquals("b", result)
        assertEquals(listOf("a", "b"), seen)
    }

    @Test
    fun `all failures return null without throwing`() {
        val seen = mutableListOf<String>()
        val result = firstSuccessfulLaunch(listOf("a", "b")) { item ->
            seen += item
            if (item == "a") throw activityNotFound()
            throw SecurityException("blocked")
        }
        assertNull(result)
        assertEquals(listOf("a", "b"), seen)
    }

    @Test
    fun `other exceptions propagate`() {
        try {
            firstSuccessfulLaunch(listOf("a")) { throw IllegalStateException("boom") }
            fail("expected IllegalStateException")
        } catch (error: IllegalStateException) {
            assertEquals("boom", error.message)
        }
    }

    /**
     * 单测用的 android.jar 里，这个异常的构造函数会抛出 Stub!。
     * 跳过构造函数才能得到真正的 ActivityNotFoundException，让捕获分支被测到。
     */
    private fun activityNotFound(): ActivityNotFoundException {
        val unsafeField = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafe = unsafeField.get(null)
        val allocate = unsafe.javaClass.getMethod("allocateInstance", Class::class.java)
        return allocate.invoke(unsafe, ActivityNotFoundException::class.java) as ActivityNotFoundException
    }
}
