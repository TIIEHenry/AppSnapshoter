package tiiehenry.android.snapshot.provider.filesystem

import android.util.Log
import kotlinx.coroutines.CancellationException
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.fs.CompressErrorCode
import tiiehenry.android.snapshot.provider.utils.normalizeTarStdErr
import java.io.InputStream
import java.util.concurrent.atomic.AtomicReference

internal const val STDERR_IN_MESSAGE = 512

/** Checks sources and target, reports start, and returns the bytes tar will read. */
internal fun prepareTarCompress(
    fileSystem: IFileSystem,
    sources: List<String>,
    targetFile: String,
    events: TaskEvents,
): Long {
    if (sources.isEmpty()) throw CompressFailure(CompressErrorCode.ERR_SOURCE_NOT_FOUND, "no files to compress")
    sources.firstOrNull { !fileSystem.exists(it) }?.let {
        throw CompressFailure(CompressErrorCode.ERR_SOURCE_NOT_FOUND, "source not exists: $it")
    }
    if (fileSystem.exists(targetFile)) throw CompressFailure(CompressErrorCode.ERR_TARGET_EXISTS, "target exists")
    events.started()
    fileSystem.mkdirs(fileSystem.getParent(targetFile) ?: "")
    var reason = "failed to calculate size"
    return measuredTreeBytes(fileSystem, sources) { reason = it }
        ?: throw CompressFailure(CompressErrorCode.ERR_IO, reason)
}

/**
 * The failure to report when a tar compression fails. A tar that failed on its own is the
 * cause of the reader errors that follow; a tar ended by [IFileSystem.stopTar] is not, so then
 * the reader's error is the cause.
 */
internal fun tarCompressFailure(tarError: Exception?, readerError: Exception?, thrown: Exception, stderr: String): Exception {
    val tarCause = tarError?.takeUnless { it is CompressFailure && it.code == CompressErrorCode.ERR_CANCELLED }
    if (tarCause != null) {
        val code = (tarCause as? CompressFailure)?.code ?: CompressErrorCode.ERR_TAR_FAILED
        val detail = stderr.trim().take(STDERR_IN_MESSAGE)
        val message = tarCause.message.orEmpty() + if (detail.isEmpty()) "" else ": $detail"
        return CompressFailure(code, message)
    }
    return readerError ?: thrown
}

/**
 * Runs tar into [consume] and reports [targetFile] through [TaskEvents.done]. The target is
 * deleted on any failure.
 */
internal suspend fun compressThroughTar(
    packageName: String,
    tag: String,
    fileSystem: IFileSystem,
    targetFile: String,
    originalSize: Long,
    cancellation: TaskCancellation,
    events: TaskEvents,
    startTar: (stderr: String, relay: String) -> Unit,
    consume: suspend (InputStream) -> Unit,
) {
    val tarError = AtomicReference<Exception?>()
    val readerError = AtomicReference<Exception?>()
    val stderr = StringBuffer()
    try {
        transferTarFifo(
            fileSystem,
            cancellation,
            startTar = { stderrPath, relayPath ->
                try {
                    startTar(stderrPath, relayPath)
                } catch (error: Exception) {
                    tarError.set(error)
                    Log.e(tag, "Tar packaging failed: ${error.message}", error)
                    throw error
                }
            },
            readStderr = { input ->
                try {
                    input.bufferedReader().forEachLine { stderr.append(it).append('\n') }
                } finally {
                    Log.i(tag, "stdErr: ${normalizeTarStdErr(packageName, stderr.toString())}")
                }
            },
            consumeRelay = { input ->
                try {
                    consume(input)
                } catch (error: Exception) {
                    readerError.compareAndSet(null, error)
                    throw error
                }
            }
        )
        when (finishCompress(cancellation.cancelled.get(), fileSystem.exists(targetFile))) {
            CompressResult.DONE -> {
                val compressedSize = fileSystem.length(targetFile)
                val md5 = FileMd5.of(fileSystem, targetFile, cancellation.cancelled::get)
                    ?: throw CompressFailure(CompressErrorCode.ERR_IO, "MD5 calculation failed")
                events.done(originalSize, compressedSize, md5)
            }
            CompressResult.CANCELLED -> throw CancellationException("Compression cancelled")
            CompressResult.MISSING -> throw CompressFailure(
                CompressErrorCode.ERR_IO, "Compression completed but target file not found"
            )
        }
    } catch (error: Exception) {
        runCatching { fileSystem.delete(targetFile) }
        throw tarCompressFailure(
            tarError.get(), readerError.get(), error, normalizeTarStdErr(packageName, stderr.toString())
        )
    }
}
