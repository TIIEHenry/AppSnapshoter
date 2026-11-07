package tiiehenry.android.snapshot.provider.filesystem.compressors.tar

import android.content.Context
import android.os.ParcelFileDescriptor
import android.util.Log
import kotlinx.coroutines.runBlocking
import tiiehenry.android.snapshot.file.ICompressCallback
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.fs.CompressErrorCode
import tiiehenry.android.snapshot.provider.filesystem.CompressFailure
import tiiehenry.android.snapshot.provider.filesystem.IAlgorithmCompressor
import tiiehenry.android.snapshot.provider.filesystem.TaskCancellation
import tiiehenry.android.snapshot.provider.filesystem.TaskEvents
import tiiehenry.android.snapshot.provider.filesystem.compressTask
import tiiehenry.android.snapshot.provider.filesystem.compressThroughTar
import tiiehenry.android.snapshot.provider.filesystem.prepareTarCompress
import tiiehenry.android.snapshot.task.ITaskHandler

/**
 * 所有File文件操作都需要通过IFileSystem
 */
internal object TarCompressor : IAlgorithmCompressor {
    private const val TAG = "TarCompressor"
    private const val CANCELLED = "Compression cancelled"

    override fun compress(
        context: Context,
        fileSystem: IFileSystem,
        dir: String,
        targetFile: String,
        excludes: List<String>,
        excludeFiles: List<String>,
        compressLevel: Int,
        callback: ICompressCallback
    ): ITaskHandler {
        Log.i(TAG, "start compress $dir to $targetFile")
        return compressTask("tar:$dir>$targetFile", callback, CANCELLED) { cancellation, events ->
            val originalSize = prepareTarCompress(fileSystem, listOf(dir), targetFile, events)
            streamToTarget(context, fileSystem, targetFile, originalSize, cancellation, events) { stderr, relay ->
                fileSystem.createTarArchive(dir, "-", excludes, excludeFiles, stderr, relay)
            }
        }
    }

    override fun compressMultiple(
        context: Context,
        fileSystem: IFileSystem,
        files: List<String>,
        targetFile: String,
        compressLevel: Int,
        callback: ICompressCallback
    ): ITaskHandler {
        Log.i(TAG, "start compress multiple files to $targetFile")
        return compressTask("tar:multiple>$targetFile", callback, CANCELLED) { cancellation, events ->
            val originalSize = prepareTarCompress(fileSystem, files, targetFile, events)
            streamToTarget(context, fileSystem, targetFile, originalSize, cancellation, events) { stderr, relay ->
                fileSystem.createTarArchiveForMultiple(files, "-", stderr, relay)
            }
        }
    }

    private fun streamToTarget(
        context: Context,
        fileSystem: IFileSystem,
        targetFile: String,
        originalSize: Long,
        cancellation: TaskCancellation,
        events: TaskEvents,
        startTar: (String, String) -> Unit
    ) = runBlocking {
        compressThroughTar(
            context.packageName, TAG, fileSystem, targetFile, originalSize, cancellation, events, startTar
        ) { input ->
            val output = fileSystem.openOutputStream(targetFile)
                ?: throw CompressFailure(CompressErrorCode.ERR_IO, "Failed to open $targetFile")
            cancellation.track { output.close() }
            ParcelFileDescriptor.AutoCloseOutputStream(output).use { out ->
                input.copyTo(out)
            }
        }
    }
}
