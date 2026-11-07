package tiiehenry.android.snapshot.provider.filesystem.compressors.zstd

import android.os.ParcelFileDescriptor
import android.util.Log
import com.github.luben.zstd.ZstdInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import tiiehenry.android.snapshot.file.ICompressCallback
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.fs.CompressErrorCode
import tiiehenry.android.snapshot.fs.IFileType
import tiiehenry.android.snapshot.provider.filesystem.CompressFailure
import tiiehenry.android.snapshot.provider.filesystem.ReliablePipeTransfer
import tiiehenry.android.snapshot.provider.filesystem.compressTask
import tiiehenry.android.snapshot.provider.filesystem.extractScratch
import tiiehenry.android.snapshot.provider.filesystem.publishExtractedDirectory
import tiiehenry.android.snapshot.provider.filesystem.shouldCommitExtract
import tiiehenry.android.snapshot.task.ITaskHandler
import java.io.IOException
import java.util.UUID

internal object ZstdDecompressor {
    private const val TAG = "ZstdDecompressor"
    private const val CANCELLED = "Decompression cancelled"

    fun decompress(
        fileSystem: IFileSystem,
        file: String,
        targetDir: String,
        callback: ICompressCallback
    ): ITaskHandler = compressTask("zstd-decompress:$file", callback, CANCELLED) { cancellation, events ->
        val scratch = extractScratch(targetDir, UUID.randomUUID().toString())
        var committed = false
        try {
            events.started()
            if (!fileSystem.exists(file)) {
                throw CompressFailure(CompressErrorCode.ERR_SOURCE_NOT_FOUND, "Source file not exists: $file")
            }
            val sourceSize = fileSystem.length(file)
            // Open the archive before touching the destination or starting
            // tar. An unreadable source cannot leave a consumer waiting.
            val descriptor = fileSystem.openInputStream(file)
                ?: throw CompressFailure(CompressErrorCode.ERR_IO, "Cannot open archive: $file")
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                ZstdInputStream(input).use { decompressed ->
                    if (!(fileSystem.mkdirs(scratch.temp) || fileSystem.fileType(scratch.temp) == IFileType.TYPE_DIR)) {
                        throw CompressFailure(CompressErrorCode.ERR_IO, "Cannot create extraction directory: ${scratch.temp}")
                    }
                    ReliablePipeTransfer().use { pipe ->
                        cancellation.track { pipe.abort(CANCELLED) }
                        cancellation.ensureActive()
                        runBlocking {
                            pipe.transfer(
                                produce = { output ->
                                    val buffer = ByteArray(128 * 1024)
                                    val started = System.nanoTime()
                                    var written = 0L
                                    var lastProgress = 0L
                                    while (true) {
                                        cancellation.ensureActive()
                                        val count = try {
                                            decompressed.read(buffer)
                                        } catch (error: IOException) {
                                            throw CompressFailure(
                                                CompressErrorCode.ERR_ZSTD_FAILED,
                                                error.message ?: "zstd stream failed"
                                            )
                                        }
                                        if (count == -1) break
                                        output.write(buffer, 0, count)
                                        written += count
                                        val elapsed = (System.nanoTime() - started) / 1_000_000
                                        if (elapsed - lastProgress >= 100) {
                                            events.progress(written, written * 1000 / elapsed.coerceAtLeast(1))
                                            lastProgress = elapsed
                                        }
                                    }
                                },
                                consume = { tarInput ->
                                    if (!fileSystem.extractTarFromFd(tarInput, scratch.temp)) {
                                        throw CompressFailure(CompressErrorCode.ERR_TAR_FAILED, "Tar extraction failed")
                                    }
                                }
                            )
                        }
                    }
                }
            }
            if (!shouldCommitExtract(cancellation.cancelled.get(), extracted = true)) {
                throw CancellationException(CANCELLED)
            }
            if (!publishExtractedDirectory(
                    scratch.temp,
                    targetDir,
                    scratch.backup,
                    fileSystem::exists,
                    fileSystem::move,
                    fileSystem::delete
                )
            ) {
                throw CompressFailure(CompressErrorCode.ERR_IO, "Failed to replace $targetDir")
            }
            committed = true
            // The target is already replaced; a size lookup failure must not report it as failed.
            val targetSize = runCatching { fileSystem.calculateSize(targetDir) }.getOrDefault(0L)
            events.done(sourceSize, targetSize, "")
        } catch (error: Exception) {
            Log.e(TAG, "Decompression failed", error)
            throw error
        } finally {
            if (!committed) runCatching { fileSystem.delete(scratch.temp) }
        }
    }
}
