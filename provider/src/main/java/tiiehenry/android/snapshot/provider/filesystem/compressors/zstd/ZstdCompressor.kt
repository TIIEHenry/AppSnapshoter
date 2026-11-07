package tiiehenry.android.snapshot.provider.filesystem.compressors.zstd

import android.content.Context
import android.os.ParcelFileDescriptor
import android.util.Log
import com.github.luben.zstd.Zstd
import com.github.luben.zstd.ZstdOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import nota.io.FlowableStreamParallelCopier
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
import java.io.IOException
import java.io.InputStream

/**
 * 所有File文件操作都需要通过IFileSystem
 */
internal object ZstdCompressor : IAlgorithmCompressor {
    private const val TAG = "ZstdCompressor"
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
        Log.i(TAG, "start compress $dir to $targetFile, level: $compressLevel")
        return compressTask("zstd:$dir>$targetFile", callback, CANCELLED) { cancellation, events ->
            val originalSize = prepareTarCompress(fileSystem, listOf(dir), targetFile, events)
            streamToTarget(context, fileSystem, targetFile, originalSize, compressLevel, cancellation, events) { stderr, relay ->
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
        Log.i(TAG, "start compress multiple files to $targetFile, level: $compressLevel")
        return compressTask("zstd:multiple>$targetFile", callback, CANCELLED) { cancellation, events ->
            val originalSize = prepareTarCompress(fileSystem, files, targetFile, events)
            streamToTarget(context, fileSystem, targetFile, originalSize, compressLevel, cancellation, events) { stderr, relay ->
                fileSystem.createTarArchiveForMultiple(files, "-", stderr, relay)
            }
        }
    }

    private fun streamToTarget(
        context: Context,
        fileSystem: IFileSystem,
        targetFile: String,
        originalSize: Long,
        compressLevel: Int,
        cancellation: TaskCancellation,
        events: TaskEvents,
        startTar: (String, String) -> Unit
    ) = runBlocking {
        compressThroughTar(
            context.packageName, TAG, fileSystem, targetFile, originalSize, cancellation, events, startTar
        ) { input ->
            compressTarStream(fileSystem, input, targetFile, compressLevel, events, cancellation)
        }
    }

    /**
     * 流式压缩 tar 文件。返回前进度协程已结束，终态回调之后不会再有进度。
     */
    private suspend fun compressTarStream(
        fileSystem: IFileSystem,
        tarInput: InputStream,
        targetFile: String,
        compressLevel: Int,
        events: TaskEvents,
        cancellation: TaskCancellation
    ) {
        val outputStream = fileSystem.openOutputStream(targetFile)
            ?: throw CompressFailure(CompressErrorCode.ERR_IO, "Failed to open $targetFile")
        cancellation.track { runCatching { outputStream.close() } }
        try {
            outputStream.use { parcelOutput ->
                val fos = ParcelFileDescriptor.AutoCloseOutputStream(parcelOutput)
                ZstdOutputStream(fos).use { zstdOutputStream ->
                    zstdOutputStream.setWorkers(Runtime.getRuntime().availableProcessors())
                    zstdOutputStream.setLevel(mapToZstdLevel(compressLevel))
                    val transformer = FlowableStreamParallelCopier(tarInput, zstdOutputStream)
                    cancellation.track { transformer.cancel() }
                    val progressJob = Job()
                    try {
                        CoroutineScope(Dispatchers.Default + progressJob).launch {
                            transformer.progressFlow.collectLatest { progress ->
                                events.progress(progress.bytesWritten, progress.speed)
                            }
                        }
                        transformer.startAndWait()
                    } finally {
                        withContext(NonCancellable) { progressJob.cancelAndJoin() }
                    }
                }
            }
        } catch (error: CompressFailure) {
            throw error
        } catch (error: IOException) {
            throw CompressFailure(CompressErrorCode.ERR_ZSTD_FAILED, error.message ?: "zstd stream failed")
        }
    }

    /**
     * 将用户友好的压缩级别 (1-9) 映射到 Zstd 实际压缩级别
     * Zstd 压缩级别范围通常是 1-22，数字越大压缩率越高但速度越慢
     * 这里将 1-9 线性映射到 1-22 范围
     *
     *         //--fast / 1	非常快	最低	低	实时数据流、网络传输、CPU 瓶颈高于 IO
     *         //2 - 5	很快	较低	低	快速备份、常用文件传输
     *         //6 - 15	中等	中等	中等	通用推荐 (速度与压缩率平衡)
     *         //16 - 19	较慢	较高	中等	长期存储、软件分发、对存储空间敏感
     *         //--ultra 20 - 22	非常慢	最高	高	一次性归档、极度追求最小文件大小
     */
    private fun mapToZstdLevel(userLevel: Int): Int {
        // 限制用户级别在 1-9 范围内
//        val clampedLevel = userLevel.coerceIn(1, 9)
        // 公式：zstdLevel = 1 + (clampedLevel - 1) * (22 - 1) / (9 - 1)
        // 线性映射：1->1, 9->22
//        val zstdLevel = 1 + (clampedLevel - 1) * 21 / 8
        val minimumValue = 1
        val maximumValue = Zstd.maxCompressionLevel()//22
        //tar 8004ms
        //1 1.96g->1.88g 10019ms 10392ms
        //3 1.96g->1.86g 10825ms 10489ms 10979ms
        //5 1.96g->1.86g 10655ms 10809ms 10712ms
        //7 1.96g->1.86g 332298ms

        //这里使用非线性映射
        val zstdLevel=when(userLevel){
            1->1
            3->3
            5->8
            7->15
            9->19
            else -> 2
        }
        Log.i(TAG, "Mapping user level $userLevel to Zstd level $zstdLevel (min: $minimumValue, max: $maximumValue)")
        return zstdLevel.coerceIn(minimumValue, maximumValue)
    }
}
