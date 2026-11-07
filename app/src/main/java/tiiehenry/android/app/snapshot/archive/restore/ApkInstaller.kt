package tiiehenry.android.app.snapshot.archive.restore

import android.util.Log
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.SnapshotApp
import tiiehenry.android.app.snapshot.archive.ArchiveItem
import tiiehenry.android.app.snapshot.archive.SharedApks
import tiiehenry.android.app.snapshot.archive.bean.MetaDataItem
import tiiehenry.android.app.snapshot.archive.make.TaskSession
import tiiehenry.android.app.snapshot.main.launch.exception.InstallFailedException
import tiiehenry.android.app.snapshot.main.launch.exception.MissingDataFileException
import tiiehenry.android.snapshot.app.IAppManager
import tiiehenry.android.snapshot.file.ICompressCallback
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.fs.CompressErrorCode
import tiiehenry.android.snapshot.fs.IFileType
import java.io.IOException
import java.nio.file.Paths
import java.util.UUID

/**
 * APK 安装器 - 负责从存档中解压并安装 APK
 */
object ApkInstaller {

    private const val TAG = "ApkInstaller"

    suspend fun installApks(
        fs: IFileSystem,
        appManager: IAppManager,
        archivedApp: tiiehenry.android.app.snapshot.group.ArchivedApp,
        archiveItem: ArchiveItem,
        dataItem: MetaDataItem,
        packageName: String,
        userId: Int,
        callback: DataItemCallback,
        session: TaskSession,
    ): Boolean {
        Log.i(TAG, "restoreApk: $packageName")
        val archiveDir = SharedApks.dir(
            archivedApp.packageDir,
            archiveItem.metaInfo.packageInfo.versionCode
        )
        val archivedApksFile = Paths.get(archiveDir, dataItem.file).toString()

        if (!fs.exists(archivedApksFile)) {
            throw MissingDataFileException(dataItem, archivedApksFile)
        }

        val tempDir = Paths.get(SnapshotApp.getInstance().cacheDir.absolutePath, "apk-${UUID.randomUUID()}").toString()
        if (!fs.mkdirs(tempDir)) throw IOException(tempDir)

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

        try {
            val decompressor = fs.compressor
            val algorithm = dataItem.algorithm.orEmpty().ifEmpty { decompressor.detectAlgorithm(archivedApksFile) }
            val task = decompressor.decompress(algorithm, archivedApksFile, tempDir, compressCallback)
            if (session.startAttached(task) != CompressErrorCode.OK) {
                throw tiiehenry.android.app.snapshot.main.launch.exception.RestoreFailedException(dataItem, errorMsg)
            }

            val apkFiles = mutableListOf<String>()
            listApkFiles(fs, tempDir, apkFiles)
            apkFiles.sortWith(installOrder)

            if (apkFiles.isEmpty()) {
                throw MissingDataFileException(dataItem, tempDir)
            }
            SharedApks.digestToVerifyBeforeInstall(archiveItem.metaInfo.packageInfo, dataItem.file)?.let { expected ->
                val actual = SharedApks.extractedDigest(apkFiles, fs::md5)
                if (actual != expected) {
                    Log.w(TAG, "legacy shared APK digest $actual differs from snapshot $expected: $packageName")
                    throw tiiehenry.android.app.snapshot.main.launch.exception.RestoreFailedException(
                        dataItem,
                        SnapshotApp.getContext().getString(R.string.archive_legacy_apk_mismatch),
                    )
                }
            }
            // pm install cannot be interrupted once started; force cancel only takes effect before it.
            if (session.isForceCancelled) {
                throw tiiehenry.android.app.snapshot.main.launch.exception.RestoreFailedException(dataItem, "cancelled")
            }

            if (apkFiles.size == 1) {
                val startTime = System.currentTimeMillis()
                val installResult = appManager.installApk(apkFiles.first(), userId)
                val endTime = System.currentTimeMillis()
                if (!installResult) {
                    throw InstallFailedException(dataItem, apkFiles.first())
                } else {
                    Log.i(TAG, "APK安装耗时: ${endTime - startTime} ms")
                }
            } else {
                val installResult = appManager.installApks(apkFiles, userId)
                if (!installResult) {
                    throw InstallFailedException(dataItem, apkFiles.joinToString(", "))
                }
            }
            return true
        } finally {
            fs.delete(tempDir)
        }
    }

    /** `base.apk` first, then by file name, so the install session sees the same order every time. */
    internal val installOrder: Comparator<String> = compareBy<String>(
        { Paths.get(it).fileName.toString() != "base.apk" },
        { Paths.get(it).fileName.toString() },
        { it },
    )

    private fun listApkFiles(fs: IFileSystem, dir: String, apkFiles: MutableList<String>) {
        if (fs.fileType(dir) != IFileType.TYPE_DIR) return
        for (file in fs.listDir(dir)) {
            val fullPath = "$dir/$file"
            if (fullPath.endsWith(".apk")) {
                apkFiles.add(fullPath)
            } else if (fs.fileType(fullPath) == IFileType.TYPE_DIR) {
                listApkFiles(fs, fullPath, apkFiles)
            }
        }
    }
}
