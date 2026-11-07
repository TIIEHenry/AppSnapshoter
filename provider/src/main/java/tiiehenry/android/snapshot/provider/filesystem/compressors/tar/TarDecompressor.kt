package tiiehenry.android.snapshot.provider.filesystem.compressors.tar

import android.os.ParcelFileDescriptor
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import tiiehenry.android.snapshot.file.ICompressCallback
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.fs.CompressErrorCode
import tiiehenry.android.snapshot.provider.filesystem.CompressFailure
import tiiehenry.android.snapshot.provider.filesystem.ReliablePipeTransfer
import tiiehenry.android.snapshot.provider.filesystem.TaskCancellation
import tiiehenry.android.snapshot.provider.filesystem.TaskEvents
import tiiehenry.android.snapshot.provider.filesystem.compressTask
import tiiehenry.android.snapshot.provider.filesystem.extractScratch
import tiiehenry.android.snapshot.provider.filesystem.publishExtractedDirectory
import tiiehenry.android.snapshot.provider.filesystem.requireExtracted
import tiiehenry.android.snapshot.provider.filesystem.shouldCommitExtract
import tiiehenry.android.snapshot.task.ITaskHandler
import java.util.UUID
import kotlin.coroutines.coroutineContext

internal object TarDecompressor {
    private const val TAG = "TarDecompressor"
    private const val CANCELLED = "Decompression cancelled"

    fun decompress(
        fileSystem: IFileSystem,
        file: String,
        targetDir: String,
        callback: ICompressCallback?
    ): ITaskHandler = compressTask("tar-decompress:$file", callback, CANCELLED) { cancellation, events ->
        if (!fileSystem.exists(file)) {
            Log.e(TAG, "Decompression error: Source file not exists: $file")
            throw CompressFailure(CompressErrorCode.ERR_SOURCE_NOT_FOUND, "Source file not exists: $file")
        }
        events.started()
        try {
            runBlocking {
                streamDecompress(fileSystem, file, targetDir, events, cancellation)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Decompress error", e)
            throw e
        }
    }

    private suspend fun streamDecompress(
        fileSystem: IFileSystem,
        sourceFile: String,
        targetDir: String,
        events: TaskEvents,
        cancellation: TaskCancellation
    ) {
        coroutineContext[Job]?.let(cancellation::bindJob)
        Log.i(TAG, "Starting stream decompress: $sourceFile to $targetDir")
        val scratch = extractScratch(targetDir, UUID.randomUUID().toString())
        var committed = false
        try {
            if (!(fileSystem.mkdirs(scratch.temp) || fileSystem.exists(scratch.temp))) {
                throw CompressFailure(CompressErrorCode.ERR_IO, "Cannot create extraction directory: ${scratch.temp}")
            }
            val sourceSize = fileSystem.length(sourceFile)
            ReliablePipeTransfer().use { pipe ->
                cancellation.track { pipe.abort(CANCELLED) }
                cancellation.ensureActive()
                pipe.transfer(
                    produce = { output ->
                        val descriptor = fileSystem.openInputStream(sourceFile)
                            ?: throw CompressFailure(CompressErrorCode.ERR_IO, "Cannot open archive: $sourceFile")
                        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                            input.copyTo(output)
                        }
                    },
                    consume = { tarInput ->
                        extractTar(fileSystem, tarInput, scratch.temp, cancellation)
                    }
                )
            }
            if (!shouldCommitExtract(cancellation.cancelled.get(), extracted = true)) {
                throw CancellationException(CANCELLED)
            }
            if (!publishExtractedDirectory(
                    scratch.temp,
                    targetDir,
                    scratch.backup,
                    fileSystem::exists,
                    fileSystem::moveExtracted,
                    fileSystem::delete
                )
            ) {
                throw CompressFailure(CompressErrorCode.ERR_IO, "Failed to replace $targetDir")
            }
            committed = true
            // The target is already replaced; a size lookup failure must not report it as failed.
            val targetSize = runCatching { fileSystem.calculateSize(targetDir) }.getOrDefault(0L)
            events.done(sourceSize, targetSize, "")
        } finally {
            if (!committed) runCatching { fileSystem.delete(scratch.temp) }
        }
    }

    private fun extractTar(
        fileSystem: IFileSystem,
        tarInput: ParcelFileDescriptor,
        targetDir: String,
        cancellation: TaskCancellation
    ) {
        Log.i(TAG, "Starting tar extract to $targetDir")
        val result = fileSystem.extractTarFromFd(tarInput, targetDir)
        if (cancellation.cancelled.get()) {
            throw CancellationException(CANCELLED)
        }
        requireExtracted(result)
    }
}
