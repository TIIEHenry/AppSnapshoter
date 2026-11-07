package tiiehenry.android.snapshot.provider.service.handler

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/** 验收：r03-5（app 侧能结束不再写输出的 Root 侧 tar），AS-25.2。 */
class TarProcessesTest {
    private fun sleeper(command: String = "sleep 30"): Process {
        val process = runCatching { ProcessBuilder("sh", "-c", command).start() }.getOrNull()
        assumeTrue("sh unavailable", process != null)
        return process!!
    }

    @Test(timeout = 10_000)
    fun `stop ends a running tar that is not writing`() {
        val processes = TarProcesses()
        val process = sleeper()
        assertTrue(processes.register("/cache/fifo-1", process))
        processes.stop("/cache/fifo-1")
        assertTrue(process.waitFor(2, TimeUnit.SECONDS))
        assertTrue(processes.unregister("/cache/fifo-1"))
    }

    @Test(timeout = 10_000)
    fun `a process that ignores SIGTERM is killed after the grace period`() {
        val processes = TarProcesses(graceMillis = 200)
        val process = sleeper("trap '' TERM; echo ready; while true; do sleep 1; done")
        process.inputStream.bufferedReader().readLine()
        assertTrue(processes.register("/cache/fifo-2", process))
        processes.stop("/cache/fifo-2")
        assertTrue(process.waitFor(3, TimeUnit.SECONDS))
    }

    @Test(timeout = 10_000)
    fun `a stop that arrives before tar starts refuses that start`() {
        val processes = TarProcesses()
        processes.stop("/cache/fifo-3")
        val process = sleeper()
        try {
            assertFalse(processes.register("/cache/fifo-3", process))
            assertTrue(processes.unregister("/cache/fifo-3"))
        } finally {
            process.destroyForcibly()
        }
    }

    @Test(timeout = 10_000)
    fun `a tar that ends normally is not reported as stopped`() {
        val processes = TarProcesses()
        val process = sleeper("exit 0")
        assertTrue(processes.register("/cache/fifo-4", process))
        process.waitFor()
        assertFalse(processes.unregister("/cache/fifo-4"))
    }

    @Test fun `early stops are bounded`() {
        val processes = TarProcesses(rememberedStops = 2)
        processes.stop("a")
        processes.stop("b")
        processes.stop("c")
        val process = sleeper()
        try {
            assertTrue(processes.register("a", process))
        } finally {
            process.destroyForcibly()
        }
    }
}
