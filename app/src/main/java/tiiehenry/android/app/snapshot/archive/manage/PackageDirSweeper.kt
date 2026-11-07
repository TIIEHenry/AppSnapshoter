package tiiehenry.android.app.snapshot.archive.manage

import tiiehenry.android.app.snapshot.archive.MetaInfoHelper
import tiiehenry.android.app.snapshot.archive.PackageDirLayout
import tiiehenry.android.app.snapshot.archive.SharedApks
import tiiehenry.android.app.snapshot.archive.SnapshotManifests
import tiiehenry.android.app.snapshot.config.CompressItems
import tiiehenry.android.app.snapshot.group.ArchivedApp
import tiiehenry.android.app.snapshot.group.GroupLog
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.fs.IFileType
import java.nio.file.Paths

/**
 * Package directories are synced: an entry another device is still writing arrives here
 * too, and deleting it deletes it there. Nothing younger than this is touched.
 */
internal const val SWEEP_MIN_AGE_MS = 24L * 60 * 60 * 1000

data class SweepReport(
    /** Stale `.snapshot-*.pending` directories deleted. */
    val removedPending: List<String> = emptyList(),
    /** Stale empty directories deleted. */
    val removedEmpty: List<String> = emptyList(),
    /** Snapshots left between the directory rename and the manifest rename, now published. */
    val published: List<String> = emptyList(),
    /** Snapshots whose manifest was put back from `meta-info.json.bak`. */
    val recovered: List<String> = emptyList(),
    /** Directories without a usable manifest left in place; they keep every shared APK. */
    val kept: List<String> = emptyList(),
)

/**
 * Cleans what an interrupted snapshot or manifest update leaves in [packageDir]. Call with
 * the package op held. Only app-made shapes are touched, and only when older than
 * [minAgeMs]: other `.`-prefixed entries (Syncthing's among them), files, reserved
 * directories and non-empty directories without a manifest stay.
 *
 * [discardApk] receives the shared APK named by a deleted pending manifest that packed one.
 */
internal fun sweepPackageDir(
    fs: IFileSystem,
    packageDir: String,
    now: Long,
    discardApk: (versionCode: Long, stem: String, size: Long) -> Unit,
    minAgeMs: Long = SWEEP_MIN_AGE_MS,
): SweepReport {
    val names = fs.listDirOrNull(packageDir) ?: return SweepReport()
    val removedPending = mutableListOf<String>()
    val removedEmpty = mutableListOf<String>()
    val published = mutableListOf<String>()
    val recovered = mutableListOf<String>()
    val kept = mutableListOf<String>()
    for (name in names) {
        if (PackageDirLayout.isReserved(name)) continue
        val dir = child(packageDir, name)
        if (fs.fileType(dir) != IFileType.TYPE_DIR) continue
        if (PackageDirLayout.isPendingSnapshot(name)) {
            if (!olderThan(fs, dir, now, minAgeMs)) continue
            val meta = SnapshotManifests.parseOrNull(fs, child(dir, MetaInfoHelper.PENDING_META_INFO_FILE_NAME))
            if (!fs.delete(dir)) continue
            removedPending += name
            val pkg = meta?.packageInfo
            if (pkg != null && !pkg.apkDigest.isNullOrBlank() &&
                ArchivedApp.manifestMatchesPackageDir(meta, packageDir) &&
                meta.dataItems.orEmpty().contains("${CompressItems.COMPRESS_ITEM_APK}${MetaInfoHelper.DATA_ITEM_FILE_EXTENSION}")
            ) {
                discardApk(pkg.versionCode, SharedApks.stem(pkg), pkg.size)
            }
            continue
        }
        if (!PackageDirLayout.mayBeSnapshot(name)) continue
        val manifest = child(dir, MetaInfoHelper.META_INFO_FILE_NAME)
        val backup = child(dir, SnapshotManifests.BACKUP_NAME)
        val temp = child(dir, SnapshotManifests.TEMP_NAME)
        val hadManifest = fs.fileType(manifest) == IFileType.TYPE_FILE
        if (hadManifest) {
            if (fs.fileType(backup) != IFileType.TYPE_NONE || fs.fileType(temp) != IFileType.TYPE_NONE) {
                SnapshotManifests.recover(fs, dir)
            }
            continue
        }
        if (fs.fileType(backup) == IFileType.TYPE_FILE) {
            if (SnapshotManifests.recover(fs, dir)) recovered += name else kept += name
            continue
        }
        val pending = child(dir, MetaInfoHelper.PENDING_META_INFO_FILE_NAME)
        if (fs.fileType(pending) == IFileType.TYPE_FILE) {
            if (!olderThan(fs, dir, now, minAgeMs)) continue
            val meta = SnapshotManifests.parseOrNull(fs, pending)
            if (meta != null && ArchivedApp.manifestMatchesPackageDir(meta, packageDir) &&
                SnapshotManifests.canRewrite(meta.formatVersion) && fs.move(pending, manifest)
            ) {
                published += name
            } else {
                kept += name
            }
            continue
        }
        val entries = fs.listDirOrNull(dir)
        if (entries != null && entries.isEmpty() && olderThan(fs, dir, now, minAgeMs) && fs.delete(dir)) {
            removedEmpty += name
        } else {
            kept += name
        }
    }
    return SweepReport(removedPending, removedEmpty, published, recovered, kept)
}

/**
 * The directory and every direct child were last modified at least [minAgeMs] before [now].
 * An unreadable listing or time, or a time in the future, is not old.
 */
internal fun olderThan(fs: IFileSystem, dir: String, now: Long, minAgeMs: Long): Boolean {
    val children = fs.listDirOrNull(dir) ?: return false
    for (path in listOf(dir) + children.map { child(dir, it) }) {
        val modified = try { fs.getLastModifiedTime(path) } catch (_: Exception) { return false }
        if (modified <= 0 || modified > now || now - modified < minAgeMs) return false
    }
    return true
}

private fun child(dir: String, name: String): String = Paths.get(dir, name).toString()

object PackageDirSweeper {
    private const val TAG = "PackageDirSweeper"

    /** [sweepPackageDir] with shared APK reclaim; the caller holds the package op. */
    fun sweep(fs: IFileSystem, packageDir: String, now: Long = System.currentTimeMillis()): SweepReport {
        val report = sweepPackageDir(fs, packageDir, now, discardApk = { versionCode, stem, size ->
            try {
                ArchiveManager.deleteSharedApkIfUnreferenced(fs, packageDir, versionCode, stem, size)
            } catch (e: Exception) {
                GroupLog.e(TAG, "shared APK reclaim failed: $packageDir apks/$versionCode/$stem", e)
            }
        })
        if (report.removedPending.isNotEmpty() || report.removedEmpty.isNotEmpty() ||
            report.published.isNotEmpty() || report.recovered.isNotEmpty()
        ) {
            GroupLog.i(TAG, "$packageDir: $report")
        }
        if (report.kept.isNotEmpty()) {
            GroupLog.w(TAG, "$packageDir: ${report.kept} have no usable manifest and keep every shared APK")
        }
        return report
    }
}
