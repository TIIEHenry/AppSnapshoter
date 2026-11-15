package tiiehenry.android.app.snapshot.archive.restore

import android.util.Log
import tiiehenry.android.app.snapshot.archive.ArchiveItem
import tiiehenry.android.app.snapshot.archive.bean.MetaDataItem
import tiiehenry.android.app.snapshot.archive.make.TaskSession
import tiiehenry.android.app.snapshot.archive.DataItemKinds
import tiiehenry.android.app.snapshot.main.launch.exception.MissingDataFileException
import tiiehenry.android.app.snapshot.main.launch.exception.MissingUidException
import tiiehenry.android.snapshot.app.IAppManager
import tiiehenry.android.snapshot.file.ICompressCallback
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.fs.CompressErrorCode
import tiiehenry.android.snapshot.provider.filesystem.ExtraItemTargets
import tiiehenry.android.snapshot.provider.filesystem.ExtraItemTargets.Rejection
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

            override fun onError(code: Int, msg: String?) {
                errorMsg = msg
                callback.onError(dataItem, tiiehenry.android.app.snapshot.main.launch.exception.RestoreFailedException(dataItem, errorMsg))
            }
        }

        val decompressor = fs.compressor
        val algorithm = dataItem.algorithm.orEmpty().ifEmpty { decompressor.detectAlgorithm(dataFile) }
        val task = decompressor.decompress(algorithm, dataFile, targetDir, compressCallback)
        val isSuccess = session.startAttached(task) == CompressErrorCode.OK

        if (!isSuccess) {
            throw tiiehenry.android.app.snapshot.main.launch.exception.RestoreFailedException(dataItem, errorMsg)
        } else {
            val errors = mutableListOf<String>()
            fs.chownRecursive(targetDir, uid, ownership.gid).orEmpty().takeIf { it.isNotEmpty() }?.let(errors::add)
            if (errors.isEmpty()) {
                for ((dir, gid) in cacheDirOwnership(dataItem.name in EXTERNAL_ITEMS, uid, targetDir)) {
                    if (fs.fileType(dir) != IFileType.TYPE_DIR) continue
                    fs.chownRecursive(dir, uid, gid).orEmpty().takeIf { it.isNotEmpty() }?.let(errors::add)
                }
            }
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
        uid: Int,
        callback: DataItemCallback,
        session: TaskSession,
    ) {
        val archiveDir = archiveItem.path
        val dataFile = Paths.get(archiveDir, dataItem.file).toString()

        if (!fs.exists(dataFile)) {
            throw MissingDataFileException(dataItem, dataFile)
        }

        // Read before mkdirs: new parents do not exist yet, and extraction replaces the target.
        val ownership = resolveExtraItemOwnership(
            target = targetPath,
            userId = archiveItem.metaInfo.userId,
            packageName = archiveItem.appInfo.packageName,
            uid = uid,
            exists = { fs.fileType(it) != IFileType.TYPE_NONE },
            contextOf = { fs.getFileSecurityContext(it).orEmpty() },
        )
        val sharedContext = if (ownership == null) {
            fs.getFileSecurityContext(targetPath).orEmpty()
        } else {
            ""
        }
        if (ownership != null) {
            Log.i(TAG, "额外项目私有目录 uid=${ownership.uid}, SELinux context: ${ownership.context}.")
        } else {
            Log.i(TAG, "额外项目原始 SELinux context: $sharedContext.")
        }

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

            override fun onError(code: Int, msg: String?) {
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
            isSuccess = session.startAttached(task) == CompressErrorCode.OK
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
                    fs::exists, fs::moveExtracted, fs::delete
                )
            }
        } finally {
            if (staging != null) fs.delete(staging)
        }

        if (!isSuccess) {
            throw tiiehenry.android.app.snapshot.main.launch.exception.RestoreFailedException(dataItem, errorMsg)
        }
        val errors = mutableListOf<String>()
        if (ownership != null) {
            fs.chownRecursive(ownership.chownPath, ownership.uid, ownership.uid).orEmpty()
                .takeIf { it.isNotEmpty() }?.let(errors::add)
            if (ownership.context.isNotEmpty()) {
                fs.setFileSecurityContext(ownership.chownPath, ownership.context, true).orEmpty()
                    .takeIf { it.isNotEmpty() }?.let(errors::add)
            }
        } else if (sharedContext.isNotEmpty()) {
            fs.setFileSecurityContext(targetPath, sharedContext, true).orEmpty()
                .takeIf { it.isNotEmpty() }?.let(errors::add)
        }
        Log.i(TAG, "恢复额外项目属主和 SELinux context: ${errors.joinToString(", ").ifEmpty { "ok" }}")
        if (errors.isNotEmpty()) {
            throw tiiehenry.android.app.snapshot.main.launch.exception.RestoreFailedException(
                dataItem,
                errors.joinToString(", "),
            )
        }
    }
}

private val EXTERNAL_ITEMS = DataItemKinds.externalItems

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

internal data class ExtraItemOwnership(
    val chownPath: String,
    val uid: Int,
    val context: String,
)

/**
 * Owner and label for an extra item inside this app's private directory.
 * Returns null for shared storage and for the package directory itself; the caller then
 * keeps the previous chcon-only behavior.
 *
 * [ExtraItemOwnership.chownPath] is the highest component this restore creates, or [target]
 * when it already exists. The label is the target's when it exists. Otherwise it is the
 * nearest existing ancestor that is the package directory or lies inside it. The walk stops
 * at that directory, so the per-user directory above it is left alone.
 *
 * Private-directory membership comes from [ExtraItemTargets], including `/data/data` as the
 * user-0 alias of `/data/user`.
 */
internal fun resolveExtraItemOwnership(
    target: String,
    userId: Int,
    packageName: String,
    uid: Int,
    exists: (String) -> Boolean,
    contextOf: (String) -> String,
): ExtraItemOwnership? {
    if (!isAppPrivateExtraTarget(target, userId, packageName)) return null
    val labelPath = if (exists(target)) {
        target
    } else {
        nearestExistingInPackage(target, userId, packageName, exists)
    }
    return ExtraItemOwnership(
        chownPath = highestNewPath(target, userId, packageName, exists),
        uid = uid,
        context = labelPath?.let(contextOf).orEmpty(),
    )
}

/** Lexical parent, using the same slash rules as [ExtraItemTargets]. */
private fun parentPath(path: String): String? {
    val trimmed = path.trimEnd('/')
    val slash = trimmed.lastIndexOf('/')
    if (slash <= 0) return null
    return trimmed.substring(0, slash)
}

/**
 * [ExtraItemTargets] reports both the per-user directory and the package directory as
 * [Rejection.PACKAGE_DIR]. The package directory is the one whose parent is also that rejection.
 */
private fun isPackageDirectory(path: String, userId: Int, packageName: String): Boolean {
    if (ExtraItemTargets.check(path, userId, packageName) != Rejection.PACKAGE_DIR) return false
    val parent = parentPath(path) ?: return false
    return ExtraItemTargets.check(parent, userId, packageName) == Rejection.PACKAGE_DIR
}

private fun isInsidePackageTree(path: String, userId: Int, packageName: String): Boolean {
    val rejection = ExtraItemTargets.check(path, userId, packageName)
    return rejection == null || isPackageDirectory(path, userId, packageName)
}

private fun isAppPrivateExtraTarget(path: String, userId: Int, packageName: String): Boolean {
    if (ExtraItemTargets.check(path, userId, packageName) != null) return false
    var current = parentPath(path)
    while (current != null) {
        when (ExtraItemTargets.check(current, userId, packageName)) {
            null -> current = parentPath(current)
            Rejection.PACKAGE_DIR -> return isPackageDirectory(current, userId, packageName)
            else -> return false
        }
    }
    return false
}

private fun nearestExistingInPackage(
    target: String,
    userId: Int,
    packageName: String,
    exists: (String) -> Boolean,
): String? {
    var current = parentPath(target)
    while (current != null && isInsidePackageTree(current, userId, packageName)) {
        if (exists(current)) return current
        current = parentPath(current)
    }
    return null
}

private fun highestNewPath(
    target: String,
    userId: Int,
    packageName: String,
    exists: (String) -> Boolean,
): String {
    if (exists(target)) return target
    var child = target
    var parent = parentPath(target)
    while (parent != null && !exists(parent) && isInsidePackageTree(parent, userId, packageName)) {
        child = parent
        parent = parentPath(parent)
    }
    return child
}

private const val PER_USER_RANGE = 100_000
private const val FIRST_APPLICATION_UID = 10_000
private const val LAST_APPLICATION_UID = 19_999
private const val FIRST_APP_CACHE_GID = 20_000

/** `UserHandle.getCacheAppGid`: -1 when [uid] is not an application uid. */
internal fun cacheAppGid(uid: Int): Int {
    if (uid < 0) return -1
    val appId = uid % PER_USER_RANGE
    if (appId !in FIRST_APPLICATION_UID..LAST_APPLICATION_UID) return -1
    return (uid / PER_USER_RANGE) * PER_USER_RANGE + appId - FIRST_APPLICATION_UID + FIRST_APP_CACHE_GID
}

internal val CACHE_SUBDIRS = listOf("cache", "code_cache")

/**
 * Group to re-apply to the `cache` and `code_cache` children of an internal data directory
 * after the tree was chowned to the app gid. The system gives them the cache gid (setgid
 * directories), which is how new cache files count toward the cache quota. External items and
 * non-application uids get nothing.
 */
internal fun cacheDirOwnership(externalItem: Boolean, uid: Int, targetDir: String): List<Pair<String, Int>> {
    if (externalItem) return emptyList()
    val gid = cacheAppGid(uid)
    if (gid < 0) return emptyList()
    return CACHE_SUBDIRS.map { Paths.get(targetDir, it).toString() to gid }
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
