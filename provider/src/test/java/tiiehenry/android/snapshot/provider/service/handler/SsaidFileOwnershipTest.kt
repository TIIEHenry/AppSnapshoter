package tiiehenry.android.snapshot.provider.service.handler

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

/** 验收：AS-03.7。 */
class SsaidFileOwnershipTest {
    @get:Rule val temp = TemporaryFolder()

    private val systemLabel = "u:object_r:system_data_file:s0"

    @Test fun `the existing owner, permission bits and label are kept`() {
        val existing = FileOwnership(1000, 1000, 0x8180 /* S_IFREG | 0600 */, systemLabel)
        assertEquals(FileOwnership(1000, 1000, 0x180, systemLabel), SsaidFileOwnership.resolve(existing, "u:object_r:other:s0"))
    }

    @Test fun `a missing file gets system 0600 and the parent label`() {
        assertEquals(FileOwnership(1000, 1000, 0x180, systemLabel), SsaidFileOwnership.resolve(null, systemLabel))
        assertEquals(FileOwnership(1000, 1000, 0x180, null), SsaidFileOwnership.resolve(null, null))
    }

    @Test fun `a file left root-owned by an earlier write goes back to system 0600`() {
        val damaged = FileOwnership(0, 0, 0x81A4 /* 0644 */, systemLabel)
        assertEquals(FileOwnership(1000, 1000, 0x180, systemLabel), SsaidFileOwnership.resolve(damaged, null))
    }

    @Test fun `an unreadable label is taken from the parent`() {
        val existing = FileOwnership(1000, 1000, 0x180, null)
        assertEquals(systemLabel, SsaidFileOwnership.resolve(existing, systemLabel).label)
    }

    @Test fun `labels are NUL-terminated on disk`() {
        assertEquals(systemLabel, SsaidFileOwnership.decodeLabel((systemLabel + "\u0000").toByteArray()))
        assertNull(SsaidFileOwnership.decodeLabel(byteArrayOf(0)))
        assertNull(SsaidFileOwnership.decodeLabel(null))
        assertArrayEquals((systemLabel + "\u0000").toByteArray(), SsaidFileOwnership.encodeLabel(systemLabel))
    }

    @Test fun `ownership is applied to an empty temporary file before the target changes`() {
        val target = temp.newFile("settings_ssaid.xml").apply { writeText("old") }
        val wanted = FileOwnership(1000, 1000, 0x180, systemLabel)
        var applied: FileOwnership? = null

        replaceOwnedFile(target, "new".toByteArray(), wanted) { path, _, ownership ->
            assertEquals(0L, java.io.File(path).length())
            assertEquals(target.parentFile, java.io.File(path).parentFile)
            assertEquals("old", target.readText())
            applied = ownership
        }

        assertEquals(wanted, applied)
        assertEquals("new", target.readText())
        assertEquals(listOf("settings_ssaid.xml"), temp.root.list()!!.toList())
    }

    @Test fun `a failure leaves the target untouched and no temporary file`() {
        val target = temp.newFile("settings_ssaid.xml").apply { writeText("old") }
        try {
            replaceOwnedFile(target, "new".toByteArray(), FileOwnership(1000, 1000, 0x180, null)) { _, _, _ ->
                throw IOException("fchown: EPERM")
            }
            fail("expected the applier failure")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("EPERM"))
        }
        assertEquals("old", target.readText())
        assertEquals(listOf("settings_ssaid.xml"), temp.root.list()!!.toList())
    }
}
