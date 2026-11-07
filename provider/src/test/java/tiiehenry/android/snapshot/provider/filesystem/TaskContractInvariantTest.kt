package tiiehenry.android.snapshot.provider.filesystem

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import tiiehenry.android.snapshot.fs.CompressErrorCode
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 联合验收 I1、I2（`dev/plans/2026-11-arch-hardening.md`）与 AS-25.2：用真实 FIFO 和不写输出、
 * 只在被 stop 时返回的「tar」，走 [TaskRun] 加 [relayTarFifo] 的生产编排。
 */
class TaskContractInvariantTest {
    private lateinit var dir: File
    private lateinit var stderrPath: File
    private lateinit var relayPath: File
    private val pool = Executors.newCachedThreadPool()

    @Before fun setUp() {
        dir = Files.createTempDirectory("task-contract").toFile()
        stderrPath = File(dir, "stderr")
        relayPath = File(dir, "relay")
        assumeTrue("mkfifo unavailable", mkfifo(stderrPath) && mkfifo(relayPath))
    }

    @After fun tearDown() {
        pool.shutdownNow()
        dir.deleteRecursively()
    }

    /** A tar blocked reading its source: never writes, returns only after stopTar, like root's destroy(). */
    private class SilentTar {
        val stopped = CountDownLatch(1)
        fun run() {
            check(stopped.await(5, TimeUnit.SECONDS)) { "tar was never stopped" }
            Thread.sleep(100)
            throw CompressFailure(CompressErrorCode.ERR_CANCELLED, "tar was stopped")
        }
    }

    private fun compressRun(
        callback: TaskRunTest.RecordingCallback,
        tar: SilentTar,
        consume: (java.io.InputStream) -> Unit = { it.copyTo(OutputStream.nullOutputStream()) },
    ) = TaskRun(callback, "Compression cancelled") { cancellation, events ->
        events.started()
        runBlocking {
            relayTarFifo(
                held(stderrPath), held(relayPath), cancellation,
                startTar = tar::run,
                stopTar = { tar.stopped.countDown() },
                readStderr = { it.readBytes() },
                consumeRelay = { consume(it) },
            )
        }
        events.done(0, 0, "md5")
    }

    @Test(timeout = 10_000)
    fun `I1 cancel interrupts a running start blocked on a silent tar`() {
        val callback = TaskRunTest.RecordingCallback()
        val tar = SilentTar()
        val run = compressRun(callback, tar)
        val result = pool.submit<Int> { run.start() }
        Thread.sleep(300)
        val cancelledAt = System.nanoTime()
        run.cancel()
        assertEquals(CompressErrorCode.ERR_CANCELLED, result.get(2, TimeUnit.SECONDS))
        assertTrue((System.nanoTime() - cancelledAt) < TimeUnit.SECONDS.toNanos(2))
        assertEquals(0L, tar.stopped.count)
        assertEquals(listOf("error:${CompressErrorCode.ERR_CANCELLED}:Compression cancelled"), callback.terminals)
    }

    @Test(timeout = 10_000)
    fun `I1 cancel before start never reaches tar`() {
        val callback = TaskRunTest.RecordingCallback()
        val tar = SilentTar()
        val run = compressRun(callback, tar)
        run.cancel()
        assertEquals(CompressErrorCode.ERR_CANCELLED, run.start())
        assertEquals(1L, tar.stopped.count)
        assertEquals(listOf("error:${CompressErrorCode.ERR_CANCELLED}:Compression cancelled"), callback.events)
    }

    @Test(timeout = 10_000)
    fun `I2 a reader failure ends a silent tar and the task in bounded time`() {
        val callback = TaskRunTest.RecordingCallback()
        val tar = SilentTar()
        val run = compressRun(callback, tar) {
            throw CompressFailure(CompressErrorCode.ERR_ZSTD_FAILED, "No space left on device")
        }
        val result = pool.submit<Int> { run.start() }
        assertEquals(CompressErrorCode.ERR_ZSTD_FAILED, result.get(3, TimeUnit.SECONDS))
        assertEquals(0L, tar.stopped.count)
        assertEquals(1, callback.terminals.size)
    }

    private fun held(path: File): HeldFifo {
        val input = pool.submit<FileInputStream> { FileInputStream(path) }
        val placeholder = FileOutputStream(path)
        return HeldFifo(input.get(5, TimeUnit.SECONDS), placeholder)
    }

    private fun mkfifo(path: File): Boolean = runCatching {
        ProcessBuilder("mkfifo", path.absolutePath).start().waitFor() == 0
    }.getOrDefault(false)
}
