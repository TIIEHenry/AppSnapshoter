package tiiehenry.android.app.snapshot.archive.manage

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// 验收：AS-02.2。
class ApkVersionDirRemovableTest {
    private val stem = "123-aa"

    @Test fun `directory holding only this stem goes once it relists empty`() {
        assertTrue(apkVersionDirRemovable(listOf("123-aa.json", "123-aa.tar.zst"), stem) { emptyList() })
    }

    @Test fun `another stem in the first listing keeps the directory`() {
        var relisted = false
        assertFalse(apkVersionDirRemovable(listOf("123-aa.json", "123-bb.json"), stem) { relisted = true; emptyList() })
        assertFalse(relisted)
    }

    @Test fun `legacy bare size name of the same size is another stem`() {
        assertFalse(apkVersionDirRemovable(listOf("123-aa.json", "123.json"), stem) { emptyList() })
    }

    @Test fun `empty first listing keeps the directory`() {
        assertFalse(apkVersionDirRemovable(emptyList(), stem) { emptyList() })
    }

    @Test fun `failed relisting is not empty`() {
        assertFalse(apkVersionDirRemovable(listOf("123-aa.json"), stem) { null })
    }

    @Test fun `file left after the deletes keeps the directory`() {
        assertFalse(apkVersionDirRemovable(listOf("123-aa.json"), stem) { listOf("123-aa.json") })
    }
}
