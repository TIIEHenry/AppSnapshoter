package tiiehenry.android.snapshot.provider.filesystem

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * 验收：AS-04.1、AS-04.2。
 *
 * Uses real FIFOs. Android opens the read end with O_NONBLOCK; on the JVM
 * the read and placeholder opens rendezvous instead, ending in the same state.
 */
class TarFifoTransferTest {
    private lateinit var dir: File
    private lateinit var stderrPath: File
    private lateinit var relayPath: File
    private val opener = Executors.newCachedThreadPool()

    @Before fun setUp() {
        dir = Files.createTempDirectory("tar-fifo").toFile()
        stderrPath = File(dir, "stderr")
        relayPath = File(dir, "relay")
        assumeTrue("mkfifo unavailable", mkfifo(stderrPath) && mkfifo(relayPath))
    }

    @After fun tearDown() {
        opener.shutdownNow()
        dir.deleteRecursively()
    }

    @Test(timeout = 10_000)
    fun `a writer that arrives late still delivers every byte`() {
        val payload = ByteArray(1024 * 1024) { it.toByte() }
        val stderrText = AtomicReference<String>()
        val received = AtomicLong(-1)
        runBlocking {
            relayTarFifo(
                held(stderrPath), held(relayPath), TaskCancellation(),
                startTar = {
                    Thread.sleep(200)
                    FileOutputStream(relayPath).use { it.write(payload) }
                    FileOutputStream(stderrPath).use { it.write("warn".toByteArray()) }
                },
                stopTar = {},
                readStderr = { stderrText.set(it.bufferedReader().readText()) },
                consumeRelay = { received.set(it.copyTo(OutputStream.nullOutputStream())) }
            )
        }
        assertEquals(payload.size.toLong(), received.get())
        assertEquals("warn", stderrText.get())
    }

    @Test(timeout = 10_000)
    fun `readers see EOF only after tar returns`() {
        val returnedAt = AtomicLong()
        val eofAt = AtomicLong()
        runBlocking {
            relayTarFifo(
                held(stderrPath), held(relayPath), TaskCancellation(),
                startTar = {
                    FileOutputStream(relayPath).use { it.write(ByteArray(10240)) }
                    Thread.sleep(300)
                    returnedAt.set(System.nanoTime())
                },
                stopTar = {},
                readStderr = { it.readBytes() },
                consumeRelay = {
                    it.copyTo(OutputStream.nullOutputStream())
                    eofAt.set(System.nanoTime())
                }
            )
        }
        assertTrue(eofAt.get() >= returnedAt.get())
    }

    @Test(timeout = 10_000)
    fun `tar failing before it opens a writer ends the transfer`() {
        try {
            runBlocking {
                relayTarFifo(
                    held(stderrPath), held(relayPath), TaskCancellation(),
                    startTar = { throw IllegalStateException("tar not started") },
                    stopTar = {},
                    readStderr = { it.readBytes() },
                    consumeRelay = { it.copyTo(OutputStream.nullOutputStream()) }
                )
            }
            fail("transfer must fail")
        } catch (error: IllegalStateException) {
            assertEquals("tar not started", error.message)
        }
    }

    @Test(timeout = 10_000)
    fun `an empty stdout is a failure even when tar returns`() {
        try {
            runBlocking {
                relayTarFifo(
                    held(stderrPath), held(relayPath), TaskCancellation(),
                    startTar = {},
                    stopTar = {},
                    readStderr = { it.readBytes() },
                    consumeRelay = { it.copyTo(OutputStream.nullOutputStream()) }
                )
            }
            fail("empty output must not count as done")
        } catch (error: IOException) {
            assertTrue(error.message!!.contains("0 bytes"))
        }
    }

    @Test(timeout = 10_000)
    fun `a consumer failure breaks the pipe instead of waiting for tar`() {
        val writerOpen = CountDownLatch(1)
        try {
            runBlocking {
                relayTarFifo(
                    held(stderrPath), held(relayPath), TaskCancellation(),
                    startTar = {
                        FileOutputStream(relayPath).use { out ->
                            writerOpen.countDown()
                            repeat(64) { out.write(ByteArray(64 * 1024)) }
                        }
                    },
                    stopTar = {},
                    readStderr = { it.readBytes() },
                    consumeRelay = {
                        writerOpen.await()
                        throw IllegalStateException("disk full")
                    }
                )
            }
            fail("transfer must fail")
        } catch (error: Exception) {
            // Either the consumer's error or tar's broken pipe may surface first.
            assertTrue(error is IllegalStateException || error is IOException)
        }
    }

    @Test fun `output shorter than an end-of-archive marker is rejected`() {
        for (bytes in listOf(0L, 511L, MIN_TAR_BYTES - 1)) {
            try {
                requireTarOutput(bytes)
                fail("$bytes bytes must be rejected")
            } catch (_: IOException) {
            }
        }
        requireTarOutput(MIN_TAR_BYTES)
        requireTarOutput(10240)
    }

    @Test fun `counting stream counts every way bytes leave it`() {
        val stream = CountingInputStream(ByteArrayInputStream(ByteArray(100)))
        stream.read()
        stream.read(ByteArray(10))
        stream.read(ByteArray(20), 5, 10)
        stream.skip(30)
        assertEquals(51L, stream.count)
        stream.copyTo(OutputStream.nullOutputStream())
        assertEquals(100L, stream.count)
        assertEquals(-1, stream.read())
        assertEquals(100L, stream.count)
    }

    private fun held(path: File): HeldFifo {
        val input = opener.submit<FileInputStream> { FileInputStream(path) }
        val placeholder = FileOutputStream(path)
        return HeldFifo(input.get(5, TimeUnit.SECONDS), placeholder)
    }

    private fun mkfifo(path: File): Boolean = runCatching {
        ProcessBuilder("mkfifo", path.absolutePath).start().waitFor() == 0
    }.getOrDefault(false)
}
