package tiiehenry.android.snapshot.provider.filesystem.compressors.tar

import android.os.ParcelFileDescriptor
import android.util.Log
import kotlinx.coroutines.CancellationException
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
import tiiehenry.android.snapshot.provider.filesystem.reportPublishedExtract
import tiiehenry.android.snapshot.provider.filesystem.requireExtracted
import tiiehenry.android.snapshot.provider.filesystem.shouldCommitExtract
import tiiehenry.android.snapshot.task.ITaskHandler
import java.util.UUID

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
        // Do not bind this Job. cancel() after shouldCommitExtract must not make
        // runBlocking throw once the target has been replaced. Earlier cancels
        // still stop via pipe.abort, the cancelled flag, and shouldCommitExtract.
        Log.i(TAG, "Starting stream decompress: $sourceFile to $targetDir")
        val scratch = extractScratch(targetDir, UUID.randomUUID().toString())
        var committed = false
        var sourceSize = 0L
        try {
            if (!(fileSystem.mkdirs(scratch.temp) || fileSystem.exists(scratch.temp))) {
                throw CompressFailure(CompressErrorCode.ERR_IO, "Cannot create extraction directory: ${scratch.temp}")
            }
            sourceSize = fileSystem.length(sourceFile)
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
            val published = publishExtractedDirectory(
                scratch.temp,
                targetDir,
                scratch.backup,
                fileSystem::exists,
                fileSystem::moveExtracted,
                fileSystem::delete
            )
            if (!published.replaced) {
                throw CompressFailure(CompressErrorCode.ERR_IO, "Failed to replace $targetDir")
            }
            if (!published.backupRemoved) {
                Log.w(TAG, "Replaced $targetDir but the previous tree remains at ${scratch.backup}")
            }
            committed = true
        } finally {
            if (!committed) runCatching { fileSystem.delete(scratch.temp) }
        }
        // Outside the try that decides failure: the target is already replaced.
        val measured = runCatching { fileSystem.calculateSize(targetDir) }
        measured.exceptionOrNull()?.let { error ->
            Log.e(TAG, "Published $targetDir but size lookup failed", error)
        }
        reportPublishedExtract(
            committed,
            cancellation.cancelled.get(),
            measured,
            sourceSize,
            events,
        )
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
