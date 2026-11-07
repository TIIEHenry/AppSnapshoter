package tiiehenry.android.app.snapshot.instance

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * `SnapshotApp.fileSystem` / `appManager` may wait for a Root service rebind, which
 * throws on the main thread. InstanceSheet runs on the main thread, so these checks
 * keep provider resolution inside IO work.
 */
class InstanceProviderThreadTest {

    @Test
    fun store_resolves_providers_lazily() {
        val lines = source("InstanceStore.kt").lines()
            .filter { it.contains(".fileSystem") || it.contains(".appManager") }
        assertTrue(lines.isNotEmpty())
        lines.forEach { line ->
            assertTrue("eager provider access: $line", line.contains("by lazy"))
        }
    }

    @Test
    fun sheet_builds_store_on_io() {
        val text = source("InstanceSheet.kt")
        val runOp = section(text, "private fun runOp(", "private fun titleOf(")
        val io = runOp.indexOf("withContext(Dispatchers.IO)")
        val store = runOp.indexOf("InstanceStore(")
        assertTrue("InstanceStore must be built inside withContext(Dispatchers.IO)", io in 0 until store)
    }

    @Test
    fun sheet_reads_file_system_only_on_io() {
        val lines = source("InstanceSheet.kt").lines()
        lines.forEachIndexed { index, line ->
            if (!line.contains(".fileSystem")) return@forEachIndexed
            val window = lines.subList((index - 6).coerceAtLeast(0), index).joinToString("\n")
            assertTrue("fileSystem outside IO at line ${index + 1}", window.contains("withContext(Dispatchers.IO)"))
        }
    }

    private fun section(text: String, startMarker: String, endMarker: String): String {
        val start = text.indexOf(startMarker)
        val end = text.indexOf(endMarker, start + 1)
        check(start >= 0 && end > start) { "$startMarker not found before $endMarker" }
        return text.substring(start, end)
    }

    private fun source(name: String): String {
        val relative = "src/main/java/tiiehenry/android/app/snapshot/instance/$name"
        val start = File(System.getProperty("user.dir").orEmpty()).absoluteFile
        var dir = start
        repeat(8) {
            val moduleFile = File(dir, relative)
            if (moduleFile.isFile) return moduleFile.readText()
            val repoFile = File(dir, "app/$relative")
            if (repoFile.isFile) return repoFile.readText()
            dir = dir.parentFile ?: return@repeat
        }
        error("$name not found from ${start.absolutePath}")
    }
}
