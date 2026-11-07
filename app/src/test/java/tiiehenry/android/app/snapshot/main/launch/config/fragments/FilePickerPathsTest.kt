package tiiehenry.android.app.snapshot.main.launch.config.fragments

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilePickerPathsTest {

    @Test
    fun `normalize trims whitespace trailing slash and redundant separators`() {
        assertEquals("/sdcard/foo", filePickerNormalize(" /sdcard/foo/ "))
        assertEquals("/sdcard/foo/bar", filePickerNormalize("/sdcard//foo/./bar"))
        assertEquals("/", filePickerNormalize("/"))
        assertEquals("", filePickerNormalize("   "))
    }

    @Test
    fun `navigate up from a child of a trailing slash root returns to the root`() {
        val root = "/sdcard/foo/"
        val child = filePickerChild(filePickerNormalize(root), "bar")
        assertEquals("/sdcard/foo/bar", child)
        assertEquals("/sdcard/foo", filePickerParentWithin(root, child))
    }

    @Test
    fun `navigate up stops at the root and never leaves it`() {
        assertNull(filePickerParentWithin("/sdcard/foo/", "/sdcard/foo"))
        assertNull(filePickerParentWithin("/sdcard/foo", "/sdcard/foo/"))
        assertNull(filePickerParentWithin("/sdcard/foo", "/sdcard/other"))
        assertNull(filePickerParentWithin("/sdcard/foo", "/sdcard/foobar/x"))
        assertEquals("/sdcard/foo/a", filePickerParentWithin("/sdcard/foo", "/sdcard/foo/a/b"))
    }

    @Test
    fun `relative path compares by path components not string prefix`() {
        assertEquals("bar/baz", filePickerRelativePath("/sdcard/foo/", "/sdcard/foo//bar/baz"))
        assertEquals("bar", filePickerRelativePath(" /sdcard/foo ", "/sdcard/foo/bar"))
        assertEquals("", filePickerRelativePath("/sdcard/foo", "/sdcard/foo"))
        assertEquals("/sdcard/foobar/x", filePickerRelativePath("/sdcard/foo", "/sdcard/foobar/x"))
    }

    @Test
    fun `resolve joins a picked relative path back onto the root`() {
        assertEquals("/storage/emulated/0/Download/x", filePickerResolve("/storage/emulated/0/", "Download/x"))
        assertEquals("/data/user/0/com.a/files", filePickerResolve("/data/user/0/com.a", "files"))
    }

    @Test
    fun `extra item browse roots stay inside the allowed domain of the group user and package`() {
        val roots = extraItemBrowseRoots("com.a").map { it.path(10, "com.a") }
        assertEquals(
            listOf("/storage/emulated/10", "/data/user/10/com.a", "/data/user_de/10/com.a"),
            roots,
        )
        assertTrue(roots.none { it.contains("Download") })
    }

    @Test
    fun `without a package only shared storage is browsable`() {
        assertEquals(listOf(ExtraItemBrowseRoot.SHARED_STORAGE), extraItemBrowseRoots(""))
    }
}
