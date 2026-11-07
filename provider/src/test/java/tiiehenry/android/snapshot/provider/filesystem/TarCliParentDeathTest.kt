package tiiehenry.android.snapshot.provider.filesystem

import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * 验收：AS-25.5。`io-tar/src/main/jni/tar-cli.c` 的启动前检查，用本机 C 编译器连同一个替身 `main`
 * 编出可执行文件，在真实进程上验证：带 [TAR_PARENT_ENV] 启动的子进程在父进程被杀后退出，
 * 父进程号对不上时不运行。没有 `cc` 或不是 Linux 时跳过。
 */
class TarCliParentDeathTest {
    companion object {
        private lateinit var workDir: File
        private lateinit var child: File

        @BeforeClass @JvmStatic fun build() {
            assumeTrue(System.getProperty("os.name").orEmpty().startsWith("Linux"))
            assumeTrue(File("/usr/bin/cc").canExecute())
            workDir = Files.createTempDirectory("tar-cli-pdeath").toFile()
            val stub = File(workDir, "stub.c").apply {
                writeText(
                    """
                    #include <stdio.h>
                    #include <stdlib.h>
                    #include <unistd.h>
                    int main(int argc, char **argv) {
                        printf("started %s\n", getenv("$TAR_PARENT_ENV") ? "env-left" : "env-cleared");
                        fflush(stdout);
                        sleep(argc > 1 ? atoi(argv[1]) : 0);
                        return 0;
                    }
                    """.trimIndent()
                )
            }
            child = File(workDir, "tar-cli")
            val compile = ProcessBuilder("/usr/bin/cc", "-o", child.path, tarCliSource().path, stub.path)
                .redirectErrorStream(true).start()
            val output = compile.inputStream.bufferedReader().readText()
            assertEquals(output, 0, compile.waitFor())
        }

        @AfterClass @JvmStatic fun clean() {
            if (::workDir.isInitialized) workDir.deleteRecursively()
        }

        private fun tarCliSource(): File {
            var dir: File? = File(System.getProperty("user.dir").orEmpty()).absoluteFile
            while (dir != null) {
                val source = File(dir, "io-tar/src/main/jni/tar-cli.c")
                if (source.isFile) return source
                dir = dir.parentFile
            }
            error("tar-cli.c not found from ${System.getProperty("user.dir")}")
        }
    }

    private fun alive(pid: Long): Boolean {
        val stat = File("/proc/$pid/stat")
        val text = runCatching { stat.readText() }.getOrNull() ?: return false
        return text.substringAfterLast(')').trim().firstOrNull() != 'Z'
    }

    private fun awaitDead(pid: Long, millis: Long): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis)
        while (System.nanoTime() < deadline) {
            if (!alive(pid)) return true
            Thread.sleep(20)
        }
        return !alive(pid)
    }

    /** sh forks the child in the background, prints its pid, and waits; returns sh and the child pid. */
    private fun launchUnderShell(withParentEnv: Boolean): Pair<Process, Long> {
        val env = if (withParentEnv) "$TAR_PARENT_ENV=$$ " else ""
        val shell = ProcessBuilder("/bin/sh", "-c", "$env\"$0\" 30 & echo pid \$!; wait", child.path)
            .redirectErrorStream(true).start()
        val reader = shell.inputStream.bufferedReader()
        var pid: Long? = null
        var started = false
        while (pid == null || !started) {
            val line = reader.readLine() ?: error("shell ended early")
            if (line.startsWith("pid ")) pid = line.removePrefix("pid ").trim().toLong()
            if (line.startsWith("started")) {
                assertEquals("started env-cleared", line)
                started = true
            }
        }
        return shell to pid
    }

    @Test fun `the child exits when the process that started it is killed`() {
        val (shell, pid) = launchUnderShell(withParentEnv = true)
        try {
            assertTrue(alive(pid))
            shell.destroyForcibly().waitFor()
            assertTrue("child $pid outlived its parent", awaitDead(pid, 3000))
        } finally {
            ProcessBuilder("kill", "-9", pid.toString()).start().waitFor()
        }
    }

    @Test fun `without the variable the child is orphaned, so the test above can tell the difference`() {
        val (shell, pid) = launchUnderShell(withParentEnv = false)
        try {
            shell.destroyForcibly().waitFor()
            assertTrue(!awaitDead(pid, 500))
        } finally {
            ProcessBuilder("kill", "-9", pid.toString()).start().waitFor()
        }
    }

    @Test fun `started with this process as parent, the child runs normally and sees no variable`() {
        val builder = ProcessBuilder(child.path, "0").redirectErrorStream(true)
        builder.environment()[TAR_PARENT_ENV] = File("/proc/self").canonicalFile.name
        val process = builder.start()
        assertEquals("started env-cleared", process.inputStream.bufferedReader().readLine())
        assertTrue(process.waitFor(5, TimeUnit.SECONDS))
        assertEquals(0, process.exitValue())
    }

    @Test fun `a parent pid that does not match or does not parse stops the child before main`() {
        listOf("1", "0", "-5", "abc", "12x", "").forEach { value ->
            val builder = ProcessBuilder(child.path, "30").redirectErrorStream(true)
            builder.environment()[TAR_PARENT_ENV] = value
            val process = builder.start()
            assertTrue(value, process.waitFor(5, TimeUnit.SECONDS))
            assertEquals(value, 127, process.exitValue())
            assertEquals(value, "", process.inputStream.bufferedReader().readText())
        }
    }
}
