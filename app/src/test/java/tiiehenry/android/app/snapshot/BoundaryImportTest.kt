package tiiehenry.android.app.snapshot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The UI reaches root only through `Providers` (AGENTS.md). `:app` depends on all of `:provider`,
 * and `internal` does not stop Java callers or reflection, so the boundary is also checked by
 * scanning `app/src/main` text: imports and inline fully qualified names alike.
 */
class BoundaryImportTest {

    @Test fun `app sources stay inside the provider and libsu allow lists`() {
        val violations = appSources().flatMap { (path, text) -> boundary.violations(path, text) }
        assertEquals(emptyList<String>(), violations)
    }

    @Test fun `registered libsu exceptions still exist`() {
        val sources = appSources().toMap()
        for (path in LIBSU_IMPORTS.keys) {
            val text = sources[path] ?: error("$path is registered in LIBSU_IMPORTS but no longer exists")
            assertTrue("$path no longer imports libsu; drop it from LIBSU_IMPORTS", LIBSU in text)
        }
    }

    @Test fun `api classes in the shared namespace are discovered`() {
        assertTrue("$PROVIDER_NS.Providers", "$PROVIDER_NS.Providers" in boundary.apiClasses)
        assertTrue(boundary.foreignProviderPackages.toString(), "nota.io" in boundary.foreignProviderPackages)
    }

    @Test fun `checker rejects provider internals, foreign provider packages and shell commands`() {
        val rejected = listOf(
            "import $PROVIDER_NS.appmanager.AppManagerImpl",
            "import $PROVIDER_NS.root.RootCommand",
            "import $PROVIDER_NS.utils.drawableToBitmap",
            "import $PROVIDER_NS.service.handler.*",
            "val s = $PROVIDER_NS.service.ISnapShotRootService.Stub.asInterface(b)",
            "import nota.io.StreamParallelCopier",
            "import com.topjohnwu.superuser.Shell\nShell.cmd(\"id\").exec()",
            "val p = ProcessBuilder(\"su\")",
            "Runtime.getRuntime().exec(\"su\")",
        )
        for (line in rejected) {
            assertTrue(line, boundary.violations("x/Probe.kt", line).isNotEmpty())
        }
        assertTrue(boundary.violations("SnapshotApp.kt", "import $LIBSU.Shell\nShell.su(\"id\")").isNotEmpty())
        assertTrue(boundary.violations("SnapshotApp.kt", "import $LIBSU.ipc.RootService").isNotEmpty())
    }

    @Test fun `checker accepts the public surface`() {
        val accepted = """
            import $PROVIDER_NS.Providers
            import $PROVIDER_NS.FileSystemProvider
            import $PROVIDER_NS.appmanager.ProvidersImpl
            import $PROVIDER_NS.filesystem.ExtraItemTargets.Rejection
            import nota.android.hiddenapi.castTo
        """.trimIndent()
        assertEquals(emptyList<String>(), boundary.violations("x/Probe.kt", accepted))
        val rootCheck = "import $LIBSU.Shell\nval isRoot = Shell.getShell().isRoot"
        assertEquals(emptyList<String>(), boundary.violations("SnapshotApp.kt", rootCheck))
        assertTrue(boundary.violations("main/MainActivity.kt", rootCheck).isNotEmpty())
    }

    private class Boundary(val apiClasses: Set<String>, val foreignProviderPackages: Set<String>) {

        fun violations(path: String, text: String): List<String> =
            providerViolations(text).map { "$path: $it" } + libsuViolations(path, text).map { "$path: $it" }

        private fun providerViolations(text: String): List<String> {
            val found = Regex("""\b${Regex.escape(PROVIDER_NS)}\.([\w.*]+)""").findAll(text).mapNotNull { match ->
                val segments = match.groupValues[1].split('.')
                val classIndex = segments.indexOfFirst { it.firstOrNull()?.isUpperCase() == true }
                val type = if (classIndex < 0) null else "$PROVIDER_NS." + segments.take(classIndex + 1).joinToString(".")
                match.value.takeUnless { type != null && (type in PROVIDER_SURFACE || type in apiClasses) }
            }
            val foreign = foreignProviderPackages.flatMap { pkg ->
                Regex("""\b${Regex.escape(pkg)}\.[\w.*]+""").findAll(text).map { it.value }.toList()
            }
            return (found + foreign).map { "provider-internal reference $it" }.toList()
        }

        private fun libsuViolations(path: String, text: String): List<String> {
            val result = mutableListOf<String>()
            val allowedImports = LIBSU_IMPORTS[path].orEmpty()
            Regex("""\b${Regex.escape(LIBSU)}\.[\w.*]+""").findAll(text)
                .filter { it.value !in allowedImports }
                .forEach { result += "libsu reference ${it.value} (only Providers may reach root)" }
            val bootstrap = path == APP_SHELL
            for (call in Regex("""\bShell\.(\w+)""").findAll(text)) {
                val member = call.groupValues[1]
                val ok = if (bootstrap) member in APP_SHELL_MEMBERS else isRootCheck(text, call.range.first)
                if (!ok) result += "Shell.$member (allowed: root check Shell.getShell().isRoot, or AppShell bootstrap)"
            }
            if (!bootstrap && ".newJob(" in text) result += "newJob() outside AppShell"
            for (pattern in PROCESS_PATTERNS) {
                if (pattern.containsMatchIn(text)) result += "process launch ${pattern.pattern}"
            }
            return result
        }

        private fun isRootCheck(text: String, start: Int) =
            text.startsWith("Shell.getShell().isRoot", start)
    }

    private fun appSources(): List<Pair<String, String>> {
        val root = File(repoRoot(), "app/src/main/java/tiiehenry/android/app/snapshot")
        return sourceFiles(root).map { it.relativeTo(root).invariantSeparatorsPath to it.readText() }
    }

    private companion object {
        const val PROVIDER_NS = "tiiehenry.android.snapshot.provider"

        /**
         * `ProvidersImpl` is the only entry to root. The filesystem types are pure helpers both
         * processes share: path checks, cancellable md5, and extraction scratch names.
         */
        val PROVIDER_SURFACE = setOf(
            "$PROVIDER_NS.appmanager.ProvidersImpl",
            "$PROVIDER_NS.filesystem.ExtraItemTargets",
            "$PROVIDER_NS.filesystem.FileMd5",
            "$PROVIDER_NS.filesystem.Md5CancelledException",
            "$PROVIDER_NS.filesystem.ExtractScratchNames",
        )

        const val LIBSU = "com.topjohnwu.superuser"
        const val APP_SHELL = "utils/AppShell.kt"

        /**
         * Paths are relative to the app package root. `AppShell` configures the libsu main shell,
         * which `RootService.bind` uses to launch the root services; `SnapshotApp` only asks
         * whether that shell is root, inside the `RootSession` it hands to the UI.
         */
        val LIBSU_IMPORTS = mapOf(
            APP_SHELL to setOf("$LIBSU.Shell"),
            "SnapshotApp.kt" to setOf("$LIBSU.Shell"),
        )

        val APP_SHELL_MEMBERS = setOf("Initializer", "Builder", "FLAG_MOUNT_MASTER", "enableVerboseLogging", "setDefaultBuilder")

        val PROCESS_PATTERNS = listOf(Regex("""\bProcessBuilder\s*\("""), Regex("""\bRuntime\.getRuntime\(\)\s*\.exec\b"""))

        val boundary by lazy {
            val root = repoRoot()
            val apiClasses = declaredTypes(File(root, "api/src/main"))
                .filter { it.startsWith("$PROVIDER_NS.") }
                .toSet()
            val foreign = packages(File(root, "provider/src/main"))
                .filterNot { it == PROVIDER_NS || it.startsWith("$PROVIDER_NS.") }
                .toSet()
            Boundary(apiClasses, foreign)
        }

        fun repoRoot(): File {
            var dir: File? = File(System.getProperty("user.dir")).absoluteFile
            while (dir != null) {
                if (File(dir, "api/src/main/java").isDirectory && File(dir, "app/src/main/java").isDirectory) return dir
                dir = dir.parentFile
            }
            error("repo root not found from ${System.getProperty("user.dir")}")
        }

        fun sourceFiles(dir: File): List<File> =
            dir.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java", "aidl") }.toList()

        fun packageOf(text: String): String? =
            Regex("""(?m)^\s*package\s+([\w.]+)""").find(text)?.groupValues?.get(1)

        fun packages(dir: File): List<String> = sourceFiles(dir).mapNotNull { packageOf(it.readText()) }

        fun declaredTypes(dir: File): List<String> = sourceFiles(dir).flatMap { file ->
            val text = file.readText()
            val pkg = packageOf(text) ?: return@flatMap emptyList()
            Regex("""\b(?:class|interface|object|parcelable)\s+(\w+)""").findAll(text)
                .map { "$pkg.${it.groupValues[1]}" }.toList()
        }
    }
}
