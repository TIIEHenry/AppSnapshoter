package tiiehenry.android.app.snapshot.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * `FileSystemProviderImpl.provide()` rejects the main thread when the root service must reconnect,
 * so facade and UI entry points must not resolve Providers on the caller's thread.
 */
class RootDepsOffMainThreadTest {

    @Test fun `repository entry points take RootDeps and never an already resolved provider`() {
        val text = source("repository/AppDataRepository.kt")
        val entries = Regex("""(?m)^    fun (\w+)\(""").findAll(text).toList()
        assertTrue(entries.size > 10)
        val offenders = entries.mapNotNull { match ->
            val params = parameterList(text, match.range.last)
            val name = match.groupValues[1]
            name.takeIf { "IFileSystem" in params || "IAppManager" in params || "Context" in params }
        }
        assertEquals(emptyList<String>(), offenders)
    }

    @Test fun `every repository entry that takes RootDeps resolves it inside the launched coroutine`() {
        val text = source("repository/AppDataRepository.kt")
        val entries = Regex("""(?m)^    fun (\w+)\(""").findAll(text)
            .filter { "deps: RootDeps" in parameterList(text, it.range.last) }
            .toList()
        assertTrue(entries.size > 10)
        for (entry in entries) {
            val body = text.substring(entry.range.first, nextMemberStart(text, entry.range.last))
            val launch = body.indexOf("scope.launch {")
            val resolve = body.indexOf("deps.resolve()")
            assertTrue(entry.groupValues[1], launch >= 0 && resolve > launch)
        }
    }

    @Test fun `SnapshotViewModel only hands provider lambdas to the repository`() {
        val text = source("SnapshotViewModel.kt")
        assertFalse(text.contains("appDeps"))
        val lambda = Regex("""^\s*(fileSystem|appManager) = \{ SnapshotApp\.getInstance\(\)\.(fileSystem|appManager) \},$""")
        val eager = text.lines().filter { line ->
            Regex("""\.(fileSystem|appManager)\b""").containsMatchIn(line) && !lambda.matches(line)
        }
        assertEquals(emptyList<String>(), eager)
    }

    @Test fun `ArchiveManager mutations and reload switch to the io dispatcher themselves`() {
        val text = source("archive/manage/ArchiveManager.kt")
        val mutate = section(text, "private suspend fun mutate(", "\n}")
        assertTrue(mutate.contains("withContext(Dispatchers.IO) { block() }"))
        val reload = text.lines().single { "suspend fun reloadArchives(" in it }
        assertTrue(reload.contains("withContext(Dispatchers.IO)"))
    }

    @Test fun `timeline export resolves the file system inside the batch coroutine`() {
        val text = source("main/timeline/TimelineBatchOperator.kt")
        val export = section(text, "fun batchExport(", "private fun exportCopyFailure(")
        val beforeLaunch = export.substringBefore("launchGlobalBatch(")
        assertFalse(beforeLaunch.contains("fileSystem"))
    }

    private fun parameterList(text: String, openParen: Int): String {
        var depth = 0
        for (i in openParen until text.length) {
            when (text[i]) {
                '(' -> depth++
                ')' -> if (--depth == 0) return text.substring(openParen, i + 1)
            }
        }
        error("unbalanced parameter list at $openParen")
    }

    private fun nextMemberStart(text: String, from: Int): Int {
        val next = Regex("""(?m)^    (fun|private|suspend|enum|internal|val|var|/\*\*)""").find(text, from)
        return next?.range?.first ?: text.length
    }

    private fun section(text: String, startMarker: String, endMarker: String): String {
        val start = text.indexOf(startMarker)
        val end = text.indexOf(endMarker, start + 1)
        check(start >= 0 && end > start) { "$startMarker not found before $endMarker" }
        return text.substring(start, end)
    }

    private fun source(relativeToPackage: String): String {
        val relative = "src/main/java/tiiehenry/android/app/snapshot/$relativeToPackage"
        var dir = File(System.getProperty("user.dir")).absoluteFile
        repeat(8) {
            val moduleFile = File(dir, relative)
            if (moduleFile.isFile) return moduleFile.readText()
            val repoFile = File(dir, "app/$relative")
            if (repoFile.isFile) return repoFile.readText()
            dir = dir.parentFile ?: return@repeat
        }
        error("$relativeToPackage not found from ${File(System.getProperty("user.dir")).absolutePath}")
    }
}
