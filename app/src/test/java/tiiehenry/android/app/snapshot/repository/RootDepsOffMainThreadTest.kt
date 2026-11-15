package tiiehenry.android.app.snapshot.repository
// 验收：AS-36.3。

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

    /** 验收：AS-36。统计、重命名、高级恢复和两个配置弹窗的 fileSystem 都在 IO 的 try 里。 */
    @Test fun `launch file system reads stay inside an io try`() {
        for (path in listOf(
            "main/launch/GroupBatchArchiver.kt",
            "main/launch/popup/ArchiveItemAdapter.kt",
            "main/launch/group/GroupConfigFragment.kt",
            "main/launch/app/AppConfigFragment.kt",
        )) {
            assertFileSystemInsideIoGuard(source(path), path)
        }
    }

    /** 验收：AS-36。收尾复用尝试开始时解析好的 fs，finally 不再解析。 */
    @Test fun `snapshot finally does not resolve the file system`() {
        val bodies = finallyBodies(source("main/launch/makearchive/SnapshotCreator.kt"))
        assertTrue(bodies.isNotEmpty())
        for (body in bodies) {
            assertFalse(body, body.contains("SnapshotApp.getInstance().fileSystem"))
        }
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

    private fun assertFileSystemInsideIoGuard(text: String, path: String) {
        val marker = "SnapshotApp.getInstance().fileSystem"
        val blocks = ioBlocks(text)
        var from = 0
        var hits = 0
        while (true) {
            val at = text.indexOf(marker, from)
            if (at < 0) break
            hits++
            val block = blocks.firstOrNull { at in it }
            assertTrue("$path:$at outside Dispatchers.IO", block != null)
            val before = text.substring(block!!.start, at)
            assertTrue(
                "$path:$at outside try/runCatching",
                before.contains("try") || before.contains("runCatching"),
            )
            from = at + marker.length
        }
        assertTrue("$path does not resolve fileSystem", hits > 0)
    }

    private fun ioBlocks(text: String): List<SourceSpan> {
        val needles = listOf("withContext(Dispatchers.IO)", "launch(Dispatchers.IO)")
        val spans = mutableListOf<SourceSpan>()
        for (needle in needles) {
            var from = 0
            while (true) {
                val at = text.indexOf(needle, from)
                if (at < 0) break
                val open = text.indexOf('{', at + needle.length)
                check(open >= 0) { needle }
                spans += SourceSpan(open, matchingBrace(text, open))
                from = at + needle.length
            }
        }
        return spans
    }

    private fun finallyBodies(text: String): List<String> {
        val bodies = mutableListOf<String>()
        var from = 0
        while (true) {
            val at = text.indexOf("finally", from)
            if (at < 0) break
            val prev = if (at == 0) ' ' else text[at - 1]
            val next = text.getOrNull(at + "finally".length)
            val word = !prev.isLetterOrDigit() && (next == null || !next.isLetterOrDigit())
            if (word) {
                val open = text.indexOf('{', at)
                val end = matchingBrace(text, open)
                bodies += text.substring(open, end + 1)
                from = end + 1
            } else {
                from = at + "finally".length
            }
        }
        return bodies
    }

    private fun matchingBrace(text: String, open: Int): Int {
        var depth = 0
        for (i in open until text.length) {
            when (text[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        error("unbalanced brace at $open")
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

private data class SourceSpan(val start: Int, val endInclusive: Int) {
    operator fun contains(index: Int) = index in start..endInclusive
}
