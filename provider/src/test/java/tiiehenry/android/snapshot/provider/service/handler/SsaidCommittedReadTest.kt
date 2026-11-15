package tiiehenry.android.snapshot.provider.service.handler
// 验收：AS-45.1。

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileNotFoundException

/** 读已提交的 SSAID 文件，目录里的文件保持原样。 */
class SsaidCommittedReadTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun `main file plus new is read from the main file and new stays`() {
        val main = temp.newFile("settings_ssaid.xml").apply { writeBytes("main".toByteArray()) }
        val pending = File(temp.root, "settings_ssaid.xml.new").apply { writeBytes("pending".toByteArray()) }

        assertArrayEquals("main".toByteArray(), readCommittedSsaid(main))

        assertArrayEquals("main".toByteArray(), main.readBytes())
        assertArrayEquals("pending".toByteArray(), pending.readBytes())
        assertEquals(
            setOf("settings_ssaid.xml", "settings_ssaid.xml.new"),
            temp.root.list()!!.toSet(),
        )
    }

    @Test fun `main file plus bak is read from bak and both files keep their bytes`() {
        val main = temp.newFile("settings_ssaid.xml").apply { writeBytes("main".toByteArray()) }
        val backup = File(temp.root, "settings_ssaid.xml.bak").apply { writeBytes("backup".toByteArray()) }

        assertArrayEquals("backup".toByteArray(), readCommittedSsaid(main))

        assertArrayEquals("main".toByteArray(), main.readBytes())
        assertArrayEquals("backup".toByteArray(), backup.readBytes())
        assertEquals(
            setOf("settings_ssaid.xml", "settings_ssaid.xml.bak"),
            temp.root.list()!!.toSet(),
        )
    }

    @Test fun `only bak is read`() {
        val main = File(temp.root, "settings_ssaid.xml")
        val backup = File(temp.root, "settings_ssaid.xml.bak").apply { writeBytes("backup".toByteArray()) }

        assertArrayEquals("backup".toByteArray(), readCommittedSsaid(main))

        assertArrayEquals("backup".toByteArray(), backup.readBytes())
        assertEquals(listOf("settings_ssaid.xml.bak"), temp.root.list()!!.toList())
    }

    @Test fun `missing main and bak throw FileNotFoundException`() {
        val main = File(temp.root, "settings_ssaid.xml")
        try {
            readCommittedSsaid(main)
            fail("expected FileNotFoundException")
        } catch (_: FileNotFoundException) {
        }
        assertEquals(0, temp.root.list()!!.size)
        assertNull(SystemSsaidFile(main).read())
    }
}
