package tiiehenry.android.snapshot.provider.filesystem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TarCliLaunchTest {
    @Test fun `executable replaces the tar word and later arguments stay in order`() {
        val command = tarCliCommand(
            "/data/app/libtar-cli.so",
            arrayOf("tar", "-cpf", "-", "-C", "/data", "--add-file=user/0/pkg", "--add-file=-secret")
        )
        assertEquals(
            listOf(
                "/data/app/libtar-cli.so",
                "-cpf",
                "-",
                "-C",
                "/data",
                "--add-file=user/0/pkg",
                "--add-file=-secret"
            ),
            command
        )
        assertFalse(command.contains("tar"))
        assertFalse(command.contains("--"))
    }

    @Test fun `only an extracted executable is accepted as tar cli`() {
        val dir = java.nio.file.Files.createTempDirectory("tar-cli").toFile()
        try {
            assertNull(resolveExtractedTarCli(dir.absolutePath))
            assertNull(resolveExtractedTarCli(dir.absolutePath + "!/lib/arm64"))
            val cli = File(dir, "libtar-cli.so")
            cli.writeBytes(byteArrayOf(0))
            assertNull(resolveExtractedTarCli(dir.absolutePath))
            assertTrue(cli.setExecutable(true))
            assertEquals(cli.absolutePath, resolveExtractedTarCli(dir.absolutePath))
        } finally {
            dir.listFiles()?.forEach { it.delete() }
            dir.delete()
        }
    }
}
