package tiiehenry.android.snapshot.provider.filesystem

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import tiiehenry.android.snapshot.file.IFileSystem
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import kotlin.coroutines.coroutineContext

private const val FIFO_PREFIX = "fifo-"
private const val FIFO_SUFFIX = ".tmp"
private const val FIFO_MODE = 420

/**
 * Shortest valid tar stream: the end-of-archive marker of two 512-byte zero
 * blocks. GNU tar's default output is a multiple of 10240 bytes.
 */
internal const val MIN_TAR_BYTES = 1024L

/**
 * Runs tar with stdout and stderr on FIFOs this process already has open.
 * Root opens those paths for write. Returns false when a FIFO cannot be
 * created; the error is already reported. Throws when tar fails, is
 * cancelled, or its stdout is too short to be an archive.
 */
internal suspend fun transferTarFifo(
    fileSystem: IFileSystem,
    cancellation: TaskCancellation,
    reportError: (String) -> Unit,
    startTar: (stderrPath: String, relayPath: String) -> Unit,
    readStderr: (InputStream) -> Unit,
    consumeRelay: suspend (InputStream) -> Unit
): Boolean {
    coroutineContext[Job]?.let(cancellation::bindJob)
    val stderrPath = fileSystem.createTempFile(FIFO_PREFIX, FIFO_SUFFIX)
    fileSystem.delete(stderrPath)
    val relayPath = fileSystem.createTempFile(FIFO_PREFIX, FIFO_SUFFIX)
    fileSystem.delete(relayPath)
    var stderr: HeldFifo? = null
    var relay: HeldFifo? = null
    try {
        if (!fileSystem.mkfifo(stderrPath, FIFO_MODE)) {
            reportError("Failed to create stderr FIFO")
            return false
        }
        if (!fileSystem.mkfifo(relayPath, FIFO_MODE)) {
            reportError("Failed to create stdout FIFO")
            return false
        }
        stderr = openHeldFifo(stderrPath)
        relay = openHeldFifo(relayPath)
        relayTarFifo(
            stderr, relay, cancellation,
            startTar = { startTar(stderrPath, relayPath) },
            readStderr = readStderr,
            consumeRelay = consumeRelay
        )
        return true
    } finally {
        stderr?.close()
        relay?.close()
        runCatching { fileSystem.delete(stderrPath) }
        runCatching { fileSystem.delete(relayPath) }
    }
}

/**
 * Readers see EOF only after [startTar] has returned or thrown, because the
 * placeholder write ends are released only then. Readers keep draining
 * while tar runs, so tar never waits on that EOF. Closing the read ends
 * makes tar's next write fail, so `callTarCli` returns on cancel.
 */
internal suspend fun relayTarFifo(
    stderr: HeldFifo,
    relay: HeldFifo,
    cancellation: TaskCancellation,
    startTar: () -> Unit,
    readStderr: (InputStream) -> Unit,
    consumeRelay: suspend (InputStream) -> Unit
) {
    fun breakPipes() {
        stderr.close()
        relay.close()
    }
    cancellation.track { breakPipes() }
    cancellation.ensureActive()
    val relayed = CountingInputStream(relay.input)
    coroutineScope {
        val tarJob = async(Dispatchers.IO) {
            try {
                startTar()
            } catch (error: Exception) {
                breakPipes()
                throw error
            } finally {
                stderr.release()
                relay.release()
            }
        }
        val stderrJob = async(Dispatchers.IO) {
            try {
                readStderr(stderr.input)
            } catch (error: Exception) {
                breakPipes()
                throw error
            }
        }
        val relayJob = async(Dispatchers.IO) {
            try {
                consumeRelay(relayed)
            } catch (error: Exception) {
                breakPipes()
                throw error
            }
        }
        awaitAll(tarJob, stderrJob, relayJob)
    }
    cancellation.ensureActive()
    requireTarOutput(relayed.count)
}

internal fun requireTarOutput(bytes: Long) {
    if (bytes < MIN_TAR_BYTES) {
        throw IOException("tar wrote $bytes bytes to stdout, not an archive")
    }
}

internal class CountingInputStream(input: InputStream) : FilterInputStream(input) {
    var count = 0L
        private set

    override fun read(): Int = super.read().also { if (it >= 0) count++ }

    override fun read(b: ByteArray, off: Int, len: Int): Int =
        super.read(b, off, len).also { if (it > 0) count += it }

    override fun skip(n: Long): Long = super.skip(n).also { count += it }
}
