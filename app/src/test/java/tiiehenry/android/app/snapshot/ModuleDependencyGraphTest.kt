package tiiehenry.android.app.snapshot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The module graph is declared twice in prose (AGENTS.md「模块依赖」and the mermaid graph in
 * `docs/architecture/overview.md`) and once in Gradle. All three must name the same edges, and
 * nothing below `:app` may name the app package: lower modules get the app's identity injected.
 */
class ModuleDependencyGraphTest {

    private val root = repoRoot()

    @Test fun `gradle project dependencies match overview graph`() {
        assertEquals(gradleGraph(), overviewGraph())
    }

    @Test fun `gradle project dependencies match AGENTS rule`() {
        assertEquals(gradleGraph(), agentsGraph())
    }

    @Test fun `parsers see the declared graph`() {
        val overview = overviewGraph()
        assertTrue(overview.toString(), "provider" in overview.getValue("app"))
        assertTrue(overview.toString(), "systemapi" in overview.getValue("provider"))
        assertTrue(agentsGraph().toString(), "io-zstd" in agentsGraph().getValue("provider"))
    }

    @Test fun `modules under provider do not name the app package`() {
        val graph = gradleGraph()
        val below = closure(graph, "provider")
        assertTrue(below.toString(), "systemapi" in below && "api" in below)
        val offenders = below.flatMap { module ->
            val dir = File(root, "$module/src/main")
            dir.walkTopDown()
                .filter { it.isFile && it.extension in setOf("kt", "java", "aidl") }
                .flatMap { file ->
                    file.readLines().mapIndexedNotNull { index, line ->
                        "${file.relativeTo(root).invariantSeparatorsPath}:${index + 1}"
                            .takeIf { APP_PACKAGE in line }
                    }
                }
                .toList()
        }
        assertEquals("inject the app's identity from above instead", emptyList<String>(), offenders)
    }

    private fun modules(): List<String> =
        Regex("""include\(\s*":([\w-]+)"\s*\)""").findAll(File(root, "settings.gradle.kts").readText())
            .map { it.groupValues[1] }.toList()

    /** Test-only configurations are not part of the module graph. */
    private fun gradleGraph(): Map<String, Set<String>> = modules().associateWith { module ->
        val build = File(root, "$module/build.gradle.kts").readText()
        Regex("""\b(\w+)\(\s*project\(\s*":([\w-]+)"\s*\)\s*\)""").findAll(build)
            .filterNot { it.groupValues[1].startsWith("test") || it.groupValues[1].startsWith("androidTest") }
            .map { it.groupValues[2] }
            .toSet()
    }

    private fun overviewGraph(): Map<String, Set<String>> {
        val text = File(root, "docs/architecture/overview.md").readText()
        val block = Regex("""## 模块依赖图\s*```mermaid\n(.*?)```""", RegexOption.DOT_MATCHES_ALL)
            .find(text)?.groupValues?.get(1) ?: error("mermaid graph under「模块依赖图」not found")
        val ids = Regex("""(?m)^\s*(\w+)\["?:([\w-]+)""").findAll(block)
            .associate { it.groupValues[1] to it.groupValues[2] }
        val edges = Regex("""(?m)^\s*(\w+)\s*-->\s*(\w+)\s*$""").findAll(block).map { match ->
            val (from, to) = match.destructured
            (ids[from] ?: error("unknown node $from")) to (ids[to] ?: error("unknown node $to"))
        }.toList()
        return graphOf(edges)
    }

    private fun agentsGraph(): Map<String, Set<String>> {
        val line = File(root, "AGENTS.md").readLines().firstOrNull { "模块依赖：" in it }
            ?: error("AGENTS.md has no「模块依赖：」line")
        val edges = Regex("""`([\w-]+)` 依赖 ((?:`[\w-]+`、?)+)""").findAll(line).flatMap { match ->
            val from = match.groupValues[1]
            Regex("""`([\w-]+)`""").findAll(match.groupValues[2]).map { from to it.groupValues[1] }
        }.toList()
        return graphOf(edges)
    }

    private fun graphOf(edges: List<Pair<String, String>>): Map<String, Set<String>> =
        modules().associateWith { module -> edges.filter { it.first == module }.map { it.second }.toSet() }
            .also { graph ->
                val unknown = edges.flatMap { listOf(it.first, it.second) }.filterNot { it in graph }
                assertEquals("modules not in settings.gradle.kts", emptyList<String>(), unknown)
            }

    private fun closure(graph: Map<String, Set<String>>, start: String): Set<String> {
        val seen = linkedSetOf(start)
        val queue = ArrayDeque(listOf(start))
        while (queue.isNotEmpty()) {
            for (next in graph[queue.removeFirst()].orEmpty()) if (seen.add(next)) queue.add(next)
        }
        return seen
    }

    private companion object {
        const val APP_PACKAGE = "tiiehenry.android.app.snapshot"

        fun repoRoot(): File {
            var dir: File? = File(System.getProperty("user.dir")).absoluteFile
            while (dir != null) {
                if (File(dir, "settings.gradle.kts").isFile && File(dir, "AGENTS.md").isFile) return dir
                dir = dir.parentFile
            }
            error("repo root not found from ${System.getProperty("user.dir")}")
        }
    }
}
