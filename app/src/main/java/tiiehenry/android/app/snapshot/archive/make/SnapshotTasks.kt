package tiiehenry.android.app.snapshot.archive.make

import tiiehenry.android.app.snapshot.archive.PackageDirLayout
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.fs.IFileType
import tiiehenry.android.snapshot.task.ITaskHandler
import java.io.IOException
import java.nio.file.Paths

/**
 * @property tasks payload tasks only, in execution order.
 * @property meta writes the pending manifest; [SnapshotCommitter] runs it after the payload.
 * @property uninstall set when the configuration uninstalls the app after a published backup.
 */
data class SnapshotTasks(
    val dir: String,
    val tasks: LinkedHashMap<String, ITaskHandler>,
    val finalDir: String = dir,
    /** Set when this snapshot packs a new shared APK instead of reusing one. */
    val stagedApk: StagedSharedApk? = null,
    val meta: ITaskHandler,
    val uninstall: ITaskHandler? = null,
)

/** Directory inside the pending snapshot where a new shared APK is packed. */
internal const val APK_STAGING_DIR = PackageDirLayout.APK_STAGING_DIR

data class StagedSharedApk(
    val stagingDir: String,
    val apkDir: String,
    val payloadName: String,
    val descriptorName: String,
    val versionCode: Long,
    val stem: String,
    val size: Long,
)

/**
 * Moves the staged payload, then its descriptor, into `apks/{versionCode}/`, replacing a
 * stale pair of the same stem. A descriptor never appears beside a missing payload.
 */
internal fun publishStagedSharedApk(fs: IFileSystem, staged: StagedSharedApk) {
    if (!fs.mkdirs(staged.apkDir) && fs.fileType(staged.apkDir) != IFileType.TYPE_DIR) {
        throw IOException(staged.apkDir)
    }
    for (name in listOf(staged.payloadName, staged.descriptorName)) {
        val target = Paths.get(staged.apkDir, name).toString()
        if (fs.exists(target) && !fs.delete(target)) throw IOException(target)
        if (!fs.move(Paths.get(staged.stagingDir, name).toString(), target)) throw IOException(target)
    }
    fs.delete(staged.stagingDir)
}

/** Destructive post-backup actions are reachable only after a verified commit. */
internal fun commitSnapshot(
    writeMetadata: () -> Unit,
    validate: () -> Unit,
    publish: () -> Unit,
    afterCommit: () -> Unit
) {
    writeMetadata()
    validate()
    publish()
    afterCommit()
}
