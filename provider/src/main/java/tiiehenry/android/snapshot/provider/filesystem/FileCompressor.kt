package tiiehenry.android.snapshot.provider.filesystem

import android.content.Context
import tiiehenry.android.snapshot.file.ICompressCallback
import tiiehenry.android.snapshot.file.IFileCompressor
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.fs.CompressorAlgorithms
import tiiehenry.android.snapshot.provider.filesystem.compressors.tar.TarCompressor
import tiiehenry.android.snapshot.provider.filesystem.compressors.tar.TarDecompressor
import tiiehenry.android.snapshot.provider.filesystem.compressors.zstd.ZstdCompressor
import tiiehenry.android.snapshot.provider.filesystem.compressors.zstd.ZstdDecompressor
import tiiehenry.android.snapshot.task.ITaskHandler

internal class FileCompressor(val fs: IFileSystem, val context: Context) : IFileCompressor.Stub() {
    override fun supportedAlgorithms(): List<String?> {
        return mutableListOf(
            CompressorAlgorithms.ALGORITHM_ZSTD,
            CompressorAlgorithms.ALGORITHM_TAR,
        )
    }

    override fun fileExtension(algorithm: String, type: String, file: String): String =
        archiveExtension(algorithm)

    override fun detectAlgorithm(file: String): String = detectArchiveAlgorithm(file)

    override fun compress(
        algorithm: String,
        dir: String,
        targetFile: String,
        excludes: List<String>,
        excludeFiles: List<String>,
        compressLevel: Int,
        callback: ICompressCallback
    ): ITaskHandler {
        when (algorithm) {
            CompressorAlgorithms.ALGORITHM_ZSTD -> {
                return ZstdCompressor.compress(
                    context,
                    fs,
                    dir,
                    targetFile,
                    excludes,
                    excludeFiles,
                    compressLevel,
                    callback
                )
            }

            else -> return TarCompressor.compress(
                context,
                fs,
                dir,
                targetFile,
                excludes,
                excludeFiles,
                compressLevel,
                callback
            )
        }
    }

    override fun compressMultiple(
        algorithm: String,
        files: List<String>,
        targetFile: String,
        compressLevel: Int,
        callback: ICompressCallback
    ): ITaskHandler {
        return when (algorithm) {

            CompressorAlgorithms.ALGORITHM_ZSTD -> {
                ZstdCompressor.compressMultiple(
                    context,
                    fs,
                    files,
                    targetFile,
                    compressLevel,
                    callback
                )
            }

            else -> {
                TarCompressor.compressMultiple(
                    context,
                    fs,
                    files,
                    targetFile,
                    compressLevel,
                    callback
                )
            }
        }
    }

    override fun checkFileValid(
        algorithm: String,
        path: String,
        size: Long,
        md5: String?
    ): Boolean {
        if (md5 == null) return false
        if (fs.calculateSize(path) != size) return false
        val actual = fs.md5(path) ?: return false
        return actual == md5
    }

    override fun decompress(
        algorithm: String,
        file: String,
        targetDir: String,
        callback: ICompressCallback
    ): ITaskHandler {
        return when (decompressAlgorithm(algorithm, file)) {
            CompressorAlgorithms.ALGORITHM_ZSTD -> {
                ZstdDecompressor.decompress(fs, file, targetDir, callback)
            }

            else -> {
                TarDecompressor.decompress(fs, file, targetDir, callback)
            }
        }
    }
}

internal fun archiveExtension(algorithm: String): String = when (algorithm) {
    CompressorAlgorithms.ALGORITHM_ZSTD -> ".tar.zst"
    else -> ".tar"
}

/**
 * Inverse of [archiveExtension]. `.apk` stays TAR for older snapshots. Unknown suffixes fall back
 * to ZSTD, the default algorithm.
 */
internal fun detectArchiveAlgorithm(file: String): String = when {
    file.endsWith(".zst") -> CompressorAlgorithms.ALGORITHM_ZSTD
    file.endsWith(".tar") || file.endsWith(".apk") -> CompressorAlgorithms.ALGORITHM_TAR
    else -> CompressorAlgorithms.ALGORITHM_ZSTD
}

/** An empty or unknown [algorithm] is detected from the file name. */
internal fun decompressAlgorithm(algorithm: String?, file: String): String = when (algorithm) {
    CompressorAlgorithms.ALGORITHM_ZSTD, CompressorAlgorithms.ALGORITHM_TAR -> algorithm
    else -> detectArchiveAlgorithm(file)
}