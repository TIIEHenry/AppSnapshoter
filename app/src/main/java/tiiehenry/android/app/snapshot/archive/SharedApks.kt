package tiiehenry.android.app.snapshot.archive

import tiiehenry.android.app.snapshot.archive.bean.MetaDataItem
import tiiehenry.android.app.snapshot.archive.bean.MetaInfo
import tiiehenry.android.app.snapshot.archive.bean.MetaPackageInfo
import tiiehenry.android.app.snapshot.instance.InstancePaths
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.fs.IFileType
import java.nio.file.Paths
import java.security.MessageDigest

/**
 * APKs shared by every snapshot of a package live at `apks/{versionCode}/{stem}.json`
 * plus one payload with the same stem.
 *
 * Manifests that record [MetaPackageInfo.getApkDigest] use `{size}-{digest}`. Manifests
 * without it resolve to the bare `{size}`; new snapshots never write, reuse or delete that
 * name because its content was never identified.
 */
object SharedApks {
    const val DIR_NAME = "apks"

    fun dir(packageDir: String, versionCode: Long): String =
        ArchivedApks.getArchivedApkDir(packageDir, versionCode)

    fun stem(size: Long, apkDigest: String?): String =
        if (apkDigest.isNullOrBlank()) size.toString() else "$size-${apkDigest.lowercase()}"

    fun stem(packageInfo: MetaPackageInfo): String = stem(packageInfo.size, packageInfo.apkDigest)

    fun descriptorName(packageInfo: MetaPackageInfo): String =
        "${stem(packageInfo)}${MetaInfoHelper.DATA_ITEM_FILE_EXTENSION}"

    /** True for the descriptor and payload of [stem]; other stems of the same size do not match. */
    fun belongsTo(fileName: String, stem: String): Boolean = fileName.substringBefore(".") == stem

    /**
     * Identity of the installed APK set, in install order (base first, then splits).
     * Null when any file could not be hashed, so no stored payload can be proven equal.
     */
    fun contentDigest(fileMd5s: List<String?>): String? {
        if (fileMd5s.isEmpty() || fileMd5s.any { it.isNullOrBlank() }) return null
        val digest = MessageDigest.getInstance("MD5")
        digest.update(fileMd5s.joinToString("\n") { it!!.lowercase() }.toByteArray())
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** A stored payload is reused only when its descriptor still describes it byte for byte. */
    fun payloadReusable(
        descriptor: MetaDataItem?,
        payloadIsFile: Boolean,
        payloadLength: () -> Long,
        payloadMd5: () -> String?,
    ): Boolean {
        if (descriptor == null || !payloadIsFile || descriptor.md5.isNullOrBlank()) return false
        return payloadLength() == descriptor.targetSize &&
            payloadMd5().equals(descriptor.md5, ignoreCase = true)
    }
}

internal sealed interface SnapshotManifest {
    data object NotSnapshot : SnapshotManifest
    data object Unreadable : SnapshotManifest
    data class Read(val meta: MetaInfo) : SnapshotManifest
}

/**
 * Whether a snapshot directory still on disk may need `apks/{versionCode}/{stem}`.
 * Reads the disk rather than the loaded archive table, which misses unparsable and
 * newly synced snapshots. A listing failure, or a directory whose manifest is missing or
 * unreadable, counts as a reference, as in `InstanceCatalog.referencesApk`.
 *
 * `IFileSystem.listDir` returns an empty list when listing fails, so a listing without
 * [mustContain] (the directory the APK is about to be deleted from) is not trusted.
 * A manifest without a digest may have been rewritten by an older version that drops
 * unknown fields, so it references both `{size}` and every `{size}-*` of its version.
 */
internal fun sharedApkReferencedOnDisk(
    entries: () -> List<String>,
    manifestOf: (String) -> SnapshotManifest,
    versionCode: Long,
    stem: String,
    mustContain: String = SharedApks.DIR_NAME,
): Boolean {
    val names = try {
        entries()
    } catch (_: Exception) {
        return true
    }
    if (mustContain !in names) return true
    return names.any { name ->
        if (name == SharedApks.DIR_NAME || name == InstancePaths.ROOT_DIR) return@any false
        val manifest = try {
            manifestOf(name)
        } catch (_: Exception) {
            SnapshotManifest.Unreadable
        }
        when (manifest) {
            SnapshotManifest.NotSnapshot -> false
            SnapshotManifest.Unreadable -> true
            is SnapshotManifest.Read -> {
                val pkg = manifest.meta.packageInfo ?: return@any true
                pkg.versionCode == versionCode && (SharedApks.stem(pkg) == stem ||
                    (pkg.apkDigest.isNullOrBlank() && stem.startsWith("${pkg.size}-")))
            }
        }
    }
}

/**
 * A directory without a committed or pending manifest is treated as unreadable, not absent.
 * So is [IFileType.TYPE_NONE]: the entry was just listed, and a failed remote `exists()`
 * also reports it.
 */
internal fun readSnapshotManifest(fs: IFileSystem, entryPath: String): SnapshotManifest {
    when (fs.fileType(entryPath)) {
        IFileType.TYPE_DIR -> Unit
        IFileType.TYPE_FILE -> return SnapshotManifest.NotSnapshot
        else -> return SnapshotManifest.Unreadable
    }
    for (name in listOf(MetaInfoHelper.META_INFO_FILE_NAME, MetaInfoHelper.PENDING_META_INFO_FILE_NAME)) {
        val manifest = Paths.get(entryPath, name).toString()
        if (fs.fileType(manifest) == IFileType.TYPE_FILE) {
            return MetaInfoHelper.read(fs, manifest)?.let { SnapshotManifest.Read(it) }
                ?: SnapshotManifest.Unreadable
        }
    }
    return SnapshotManifest.Unreadable
}
