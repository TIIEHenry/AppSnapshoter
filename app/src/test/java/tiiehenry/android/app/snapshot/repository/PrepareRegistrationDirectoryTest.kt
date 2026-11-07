package tiiehenry.android.app.snapshot.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import tiiehenry.android.snapshot.fs.IFileType

/** 验收：AS-09.2。 */
class PrepareRegistrationDirectoryTest {

    @Test
    fun `existing directory is accepted without mkdirs`() {
        var mkdirs = 0
        val error = prepareRegistrationDirectory("/g", { IFileType.TYPE_DIR }) { mkdirs++; true }

        assertNull(error)
        assertEquals(0, mkdirs)
    }

    @Test
    fun `missing directory is created and checked again`() {
        var created = false
        val error = prepareRegistrationDirectory(
            "/g",
            { if (created) IFileType.TYPE_DIR else IFileType.TYPE_NONE },
        ) { created = true; true }

        assertNull(error)
    }

    @Test
    fun `mkdirs failure is an error`() {
        assertNotNull(prepareRegistrationDirectory("/g", { IFileType.TYPE_NONE }) { false })
    }

    @Test
    fun `mkdirs reporting success without a directory afterwards is an error`() {
        assertNotNull(prepareRegistrationDirectory("/g", { IFileType.TYPE_NONE }) { true })
    }

    @Test
    fun `file or unknown node at the path is an error without mkdirs`() {
        for (type in listOf(IFileType.TYPE_FILE, IFileType.TYPE_OTHER)) {
            var mkdirs = 0
            val error = prepareRegistrationDirectory("/g", { type }) { mkdirs++; true }

            assertNotNull(error)
            assertEquals(0, mkdirs)
        }
    }
}
