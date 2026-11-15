package tiiehenry.android.snapshot.provider.filesystem
// 验收：AS-44.1。

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class DeleteEntryTest {
    @Test fun `a child that cannot be deleted does not spare its siblings`() {
        val deleted = mutableListOf<String>()
        val ok = deleteChildrenThenSelf(
            listOf("stuck", "gone", "also"),
            deleteChild = { name ->
                deleted += name
                name != "stuck"
            },
            deleteSelf = {
                deleted += "self"
                true
            },
        )
        assertFalse(ok)
        assertEquals(listOf("stuck", "gone", "also", "self"), deleted)
    }

    @Test fun `a child that throws does not spare its siblings`() {
        val deleted = mutableListOf<String>()
        val ok = deleteChildrenThenSelf(
            listOf("busy", "next"),
            deleteChild = { name ->
                deleted += name
                if (name == "busy") throw IOException("busy")
                true
            },
            deleteSelf = {
                deleted += "self"
                true
            },
        )
        assertFalse(ok)
        assertEquals(listOf("busy", "next", "self"), deleted)
    }

    @Test fun `a missing child list fails without deleting the directory`() {
        var self = false
        val ok = deleteChildrenThenSelf(null, { error("child") }) {
            self = true
            true
        }
        assertFalse(ok)
        assertFalse(self)
    }

    @Test fun `an empty directory is deleted`() {
        var self = false
        val ok = deleteChildrenThenSelf(emptyList(), { error("child") }) {
            self = true
            true
        }
        assertTrue(ok)
        assertTrue(self)
    }
}
