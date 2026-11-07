package tiiehenry.android.app.snapshot.archive.restore

import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.Executors

class AdvancedRestoreRefreshTest {
    @Test fun `success and failure both refresh on the main dispatcher and not on the io dispatcher`() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { Thread(it, "archive-io") }
        val mainExecutor = Executors.newSingleThreadExecutor { Thread(it, "archive-main") }
        val io = ioExecutor.asCoroutineDispatcher()
        val main = mainExecutor.asCoroutineDispatcher()
        try {
            suspend fun attempt(fail: Boolean): List<String> {
                val events = mutableListOf<String>()
                withContext(io) {
                    finishSingleRestore(
                        restore = {
                            events += "work:${Thread.currentThread().name}"
                            if (fail) error("restore failed")
                        },
                        onFailure = { events += "fail:${Thread.currentThread().name}" },
                        updateCurrent = { events += "refresh:${Thread.currentThread().name}" },
                        mainDispatcher = main,
                    )
                }
                return events
            }
            assertEquals(listOf("archive-io", "archive-main"), threadNames(attempt(false)))
            assertEquals(
                listOf("archive-io", "archive-io", "archive-main"),
                threadNames(attempt(true)),
            )
        } finally {
            ioExecutor.shutdownNow()
            mainExecutor.shutdownNow()
        }
    }

    @Test fun `every single restore entry goes through the guarded launcher that refreshes via finishSingleRestore`() {
        val text = restorerSource()
        for ((entry, next) in listOf(
            "fun restoreArchiveItem(" to "fun restoreAdvanced(",
            "fun restoreAdvanced(" to "fun restoreLatest(",
            "fun restoreLatest(" to "private fun launchSingleRestore(",
        )) {
            assertTrue(entry, section(text, entry, next).contains("launchSingleRestore("))
        }
        val launcher = section(text, "private fun launchSingleRestore(", "private suspend fun restoreArchive(")
        assertTrue(launcher.contains("finishSingleRestore("))
        assertTrue(launcher.contains("restoreUnderPackageOp("))
        assertTrue(launcher.contains("archivedApp.packageDir"))
        assertTrue(launcher.contains("appOpKey(archivedApp.appInfo.userId, archivedApp.appInfo.packageName)"))
    }

    private fun threadNames(events: List<String>): List<String> =
        events.map { it.substringAfter(':').substringBefore(" @") }

    private fun section(text: String, startMarker: String, endMarker: String): String {
        val start = text.indexOf(startMarker)
        val end = text.indexOf(endMarker, start + 1)
        check(start >= 0 && end > start) { "$startMarker not found before $endMarker" }
        return text.substring(start, end)
    }

    private fun restorerSource(): String {
        val relative = "src/main/java/tiiehenry/android/app/snapshot/archive/restore/ArchiveRestorer.kt"
        var dir = File(System.getProperty("user.dir")).absoluteFile
        repeat(8) {
            val moduleFile = File(dir, relative)
            if (moduleFile.isFile) return moduleFile.readText()
            val repoFile = File(dir, "app/$relative")
            if (repoFile.isFile) return repoFile.readText()
            dir = dir.parentFile ?: return@repeat
        }
        error("ArchiveRestorer.kt not found from ${File(System.getProperty("user.dir")).absolutePath}")
    }
}
