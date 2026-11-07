package tiiehenry.android.snapshot.provider.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class RootCommandTest {

    // android.jar has no ProcessHandle, so liveness is read from /proc.
    private fun liveProcessesWithArgv(argv: List<String>): List<String> {
        val expected = argv.joinToString("\u0000")
        return File("/proc").listFiles { f -> f.name.all(Char::isDigit) }.orEmpty().filter { dir ->
            val cmdline = runCatching { File(dir, "cmdline").readText() }.getOrNull() ?: return@filter false
            val state = runCatching { File(dir, "stat").readText().substringAfterLast(") ").firstOrNull() }.getOrNull()
            cmdline.trimEnd('\u0000') == expected && state != 'Z'
        }.map { it.name }
    }

    @Test fun `timeout kills the process it started and returns promptly`() {
        assumeTrue(File("/bin/sleep").canExecute() && File("/proc/self/cmdline").exists())
        val argv = listOf("/bin/sleep", "30")
        val started = System.nanoTime()
        val result = RootCommand.run(argv, timeoutSeconds = 1)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000

        assertEquals(-1, result.code)
        assertTrue(result.output, result.output.contains("may still be running"))
        assertTrue(result.output, result.output.endsWith("/bin/sleep 30"))
        assertTrue("took ${elapsedMs}ms", elapsedMs < 3_000)
        assertFalse(result.isSuccess)
        assertEquals(emptyList<String>(), liveProcessesWithArgv(argv))
    }
}
