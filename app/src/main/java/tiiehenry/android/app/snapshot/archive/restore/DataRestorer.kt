package tiiehenry.android.app.snapshot.archive.restore

import android.util.Log
import kotlinx.coroutines.delay
import tiiehenry.android.app.snapshot.archive.ArchiveItem
import tiiehenry.android.app.snapshot.archive.bean.MetaDataItem
import tiiehenry.android.app.snapshot.archive.make.TaskSession
import tiiehenry.android.app.snapshot.config.CompressItems
import tiiehenry.android.app.snapshot.main.launch.exception.MissingDataFileException
import tiiehenry.android.app.snapshot.main.launch.exception.MissingUidException
import tiiehenry.android.snapshot.app.IAppManager
import tiiehenry.android.snapshot.file.ICompressCallback
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.fs.CompressState
import java.nio.file.Paths
import java.util.UUID
import tiiehenry.android.snapshot.fs.IFileType

/**
 * 数据恢复器 - 负责恢复应用数据目录和额外项目
 */
object DataRestorer {

    private const val TAG = "DataRestorer"

    suspend fun restoreData(
        fs: IFileSystem,
        appManager: IAppManager,
        archiveItem: ArchiveItem,
        dataItem: MetaDataItem,
        targetDir: String,
        callback: DataItemCallback,
        session: TaskSession,
    ) {
        val archiveDir = archiveItem.path
        val dataFile = Paths.get(archiveDir, dataItem.file).toString()

        if (!fs.exists(dataFile)) {
            throw MissingDataFileException(dataItem, dataFile)
        }

        val packageName = archiveItem.appInfo.packageName
        val packageInfo = appManager.getPackageInfo(
            packageName,
            0,
            archiveItem.metaInfo.userId
        )
        val uid = packageInfo?.applicationInfo?.uid ?: throw MissingUidException(
            dataItem,
            packageName
        )

        val parentDir = fs.getParent(targetDir) ?: ""
        if (parentDir.isNotEmpty()) {
            fs.mkdirs(parentDir)
        }
        if (targetDir.endsWith("/" + archiveItem.metaInfo.userId)) {
            throw IllegalArgumentException("！！！！！！！！！！！！ wrong dir: $targetDir")
        }
        // Read before decompression: publishing the extracted tree replaces targetDir, and the
        // replacement carries the source device's group, not this device's.
        val ownership = resolveRestoreOwnership(
            externalItem = dataItem.name in EXTERNAL_ITEMS,
            uid = uid,
            targetExists = fs.fileType(targetDir) != IFileType.TYPE_NONE,
            targetGid = { fs.getGid(targetDir) },
            parentGid = { if (parentDir.isEmpty()) -1 else fs.getGid(parentDir) },
            targetContext = { fs.getFileSecurityContext(targetDir).orEmpty() },
            parentContext = { if (parentDir.isEmpty()) "" else fs.getFileSecurityContext(parentDir).orEmpty() },
        )
        Log.i(TAG, "Restore owner gid=${ownership.gid}, SELinux context: ${ownership.context}.")
        if (ownership.gid < 0) {
            throw tiiehenry.android.app.snapshot.main.launch.exception.RestoreFailedException(
                dataItem, "Cannot read gid of $targetDir"
            )
        }

        var errorMsg: String? = null
        val compressCallback = object : ICompressCallback.Stub() {
            override fun onStart() {
                callback.onStart(dataItem)
            }

            override fun onProgress(bytesWritten: Long, bytesPerS: Long) {
                callback.onProgress(dataItem, bytesWritten, bytesPerS)
            }

            override fun onDone(originSize: Long, targetSize: Long, md5: String) {
                callback.onDone(dataItem, originSize, targetSize, md5)
            }

            override fun onError(msg: String?) {
                errorMsg = msg
                callback.onError(dataItem, tiiehenry.android.app.snapshot.main.launch.exception.RestoreFailedException(dataItem, errorMsg))
            }
        }

        val decompressor = fs.compressor
        val algorithm = dataItem.algorithm.orEmpty().ifEmpty { decompressor.detectAlgorithm(dataFile) }
        val task = decompressor.decompress(algorithm, dataFile, targetDir, compressCallback)
        session.startAttached(task)

        var state = task.state()
        while (state == CompressState.COMPRESS_STATE_RUNNING || state == CompressState.COMPRESS_STATE_NONE) {
            delay(100)
            state = task.state()
        }
        val isSuccess = state == CompressState.COMPRESS_STATE_COMPLETE

        if (!isSuccess) {
            throw tiiehenry.android.app.snapshot.main.launch.exception.RestoreFailedException(dataItem, errorMsg)
        } else {
            val errors = mutableListOf<String>()
            fs.chownRecursive(targetDir, uid, ownership.gid).orEmpty().takeIf { it.isNotEmpty() }?.let(errors::add)
            if (ownership.context.isNotEmpty()) {
                fs.setFileSecurityContext(targetDir, ownership.context, true).orEmpty()
                    .takeIf { it.isNotEmpty() }?.let(errors::add)
            }
            Log.i(TAG, "Restore owner and SELinux context: ${errors.joinToString(", ").ifEmpty { "ok" }}")
            if (errors.isNotEmpty()) {
                throw tiiehenry.android.app.snapshot.main.launch.exception.RestoreFailedException(dataItem, errors.joinToString(", "))
            }
        }
    }

    suspend fun restoreExtraItem(
        fs: IFileSystem,
        archiveItem: ArchiveItem,
        dataItem: MetaDataItem,
        targetPath: String,
        callback: DataItemCallback,
        session: TaskSession,
    ) {
        val archiveDir = archiveItem.path
        val dataFile = Paths.get(archiveDir, dataItem.file).toString()

        if (!fs.exists(dataFile)) {
            throw MissingDataFileException(dataItem, dataFile)
        }

        val pathContext = fs.getFileSecurityContext(targetPath).orEmpty()

        Log.i(TAG, "额外项目原始 SELinux context: $pathContext.")

        val parentDir = fs.getParent(targetPath) ?: ""
        if (parentDir.isNotEmpty()) {
            fs.mkdirs(parentDir)
        }

        var errorMsg: String? = null
        val compressCallback = object : ICompressCallback.Stub() {
            override fun onStart() {
                callback.onStart(dataItem)
            }

            override fun onProgress(bytesWritten: Long, bytesPerS: Long) {
                callback.onProgress(dataItem, bytesWritten, bytesPerS)
            }

            override fun onDone(originSize: Long, targetSize: Long, md5: String) {
                callback.onDone(dataItem, originSize, targetSize, md5)
            }

            override fun onError(msg: String?) {
                errorMsg = msg
                callback.onError(dataItem, tiiehenry.android.app.snapshot.main.launch.exception.RestoreFailedException(dataItem, errorMsg))
            }
        }

        val decompressor = fs.compressor
        val algorithm = dataItem.algorithm.orEmpty().ifEmpty { decompressor.detectAlgorithm(dataFile) }
        val staging = if (dataItem.isSourceFile) {
            Paths.get(parentDir, ".snapshot-restore-${UUID.randomUUID()}").toString().also {
                if (!fs.mkdirs(it)) throw IllegalStateException(it)
            }
        } else null
        var isSuccess: Boolean
        try {
            val task = decompressor.decompress(algorithm, dataFile, staging ?: targetPath, compressCallback)
            session.startAttached(task)
            var state = task.state()
            while (state == CompressState.COMPRESS_STATE_RUNNING || state == CompressState.COMPRESS_STATE_NONE) {
                delay(100)
                state = task.state()
            }
            isSuccess = state == CompressState.COMPRESS_STATE_COMPLETE
            if (isSuccess && staging != null) {
                val expectedName = Paths.get(targetPath).fileName.toString()
                val children = fs.listDir(staging)
                val restoredFile = Paths.get(staging, expectedName).toString()
                if (children != listOf(expectedName) || fs.fileType(restoredFile) != IFileType.TYPE_FILE ||
                    fs.fileType(targetPath) == IFileType.TYPE_DIR) {
                    throw IllegalStateException(targetPath)
                }
                replaceRestoredFile(
                    restoredFile, targetPath,
                    Paths.get(parentDir, ".snapshot-original-${UUID.randomUUID()}").toString(),
                    fs::exists, fs::move, fs::delete
                )
            }
        } finally {
            if (staging != null) fs.delete(staging)
        }

        if (!isSuccess) {
            throw tiiehenry.android.app.snapshot.main.launch.exception.RestoreFailedException(dataItem, errorMsg)
        } else {
            val error = if (pathContext.isNotEmpty()) {
                fs.setFileSecurityContext(targetPath, pathContext, true).orEmpty()
            } else ""
            Log.i(TAG, "恢复额外项目 SELinux context: ${error.ifEmpty { "ok" }}")
            if (error.isNotEmpty()) {
                throw tiiehenry.android.app.snapshot.main.launch.exception.RestoreFailedException(dataItem, error)
            }
        }
    }
}

private val EXTERNAL_ITEMS = setOf(
    CompressItems.COMPRESS_ITEM_DATA,
    CompressItems.COMPRESS_ITEM_OBB,
    CompressItems.COMPRESS_ITEM_MEDIA,
)

internal data class RestoreOwnership(val gid: Int, val context: String)

/**
 * Group and SELinux label to apply to a restored data directory, read on this device before
 * the directory is replaced.
 *
 * Internal directories (`user`, `user_de`) take the app uid as group. Their parent
 * (`/data/user/{u}`) carries a system label, so a missing internal target gets no relabel.
 * External `data`/`obb`/`media` directories under `/data/media/{u}/Android/...` may not exist
 * until the app first runs; then the group and label come from that parent, as a package
 * directory created there would inherit them.
 */
internal fun resolveRestoreOwnership(
    externalItem: Boolean,
    uid: Int,
    targetExists: Boolean,
    targetGid: () -> Int,
    parentGid: () -> Int,
    targetContext: () -> String,
    parentContext: () -> String,
): RestoreOwnership = when {
    !externalItem -> RestoreOwnership(uid, if (targetExists) targetContext() else "")
    targetExists -> RestoreOwnership(targetGid(), targetContext())
    else -> RestoreOwnership(parentGid(), parentContext())
}

/** Replace only the requested file; preserve the previous file if publishing fails. */
internal fun replaceRestoredFile(
    restored: String,
    target: String,
    original: String,
    exists: (String) -> Boolean,
    move: (String, String) -> Boolean,
    delete: (String) -> Boolean
) {
    val hadOriginal = exists(target)
    if (hadOriginal && !move(target, original)) throw IllegalStateException(target)
    try {
        if (!move(restored, target)) throw IllegalStateException(target)
    } catch (e: Exception) {
        if (hadOriginal && !move(original, target)) {
            e.addSuppressed(IllegalStateException(original))
        }
        throw e
    }
    if (hadOriginal) delete(original)
}
