package tiiehenry.android.app.snapshot.archive.restore

import tiiehenry.android.app.snapshot.archive.MetaInfoHelper
import tiiehenry.android.app.snapshot.archive.SharedApks
import tiiehenry.android.app.snapshot.archive.bean.MetaDataItem
import tiiehenry.android.app.snapshot.archive.bean.MetaInfo
import tiiehenry.android.app.snapshot.archive.bean.MetaPermission
import tiiehenry.android.app.snapshot.config.CompressItems
import tiiehenry.android.app.snapshot.group.ArchivedApp
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.fs.IFileType
import tiiehenry.android.snapshot.provider.filesystem.ExtraItemTargets
import tiiehenry.android.snapshot.provider.filesystem.FileMd5
import tiiehenry.android.snapshot.provider.filesystem.Md5CancelledException
import java.nio.file.Paths
import java.util.concurrent.CancellationException

/** @property extraItemName set when [invalidPath] is an extra item target outside its domain. */
internal class ArchiveValidationException(
    val invalidPath: String,
    cause: Throwable? = null,
    val extraItemName: String? = null,
) : Exception(invalidPath, cause)

internal class ArchivePackageMismatchException(val foundPackage: String, val directoryPackage: String) :
    Exception("package $foundPackage does not match archive directory $directoryPackage")

/** The preflight stopped between or inside payload checks; nothing has been modified. */
internal class PreflightCancelledException : CancellationException("preflight cancelled")

/** Restore proceeds, but the user is told what was not restored. */
internal enum class RestoreWarning {
    /** Legacy manifest without a permissions state and no permissions.json. */
    PERMISSIONS_MISSING,
    /** Legacy manifest without a permissions state whose permissions.json cannot be parsed. */
    PERMISSIONS_UNREADABLE,
    PERMISSIONS_NOT_BACKED_UP,
    SSAID_NOT_BACKED_UP,
    /** Raised after the data items were applied, so it does not fail the restore. */
    SSAID_RESTORE_FAILED,
}

internal data class PreparedRestore(
    val dataItems: MutableList<MetaDataItem>,
    val extraItems: Map<MetaDataItem, String>,
    /** Null when permissions are not checked or the snapshot holds none to restore. */
    val permissions: List<MetaPermission>? = null,
    val warnings: List<RestoreWarning> = emptyList(),
)

/** Checks the original manifest before any application or destination is modified. */
internal object RestorePreflight {
    /**
     * The restore target and the uid that owns restored files must both be the package named by
     * [packageDir]; neither the manifest nor the in-memory [targetPackage] may redirect them.
     */
    fun requirePackageMatchesDir(metaInfo: MetaInfo, targetPackage: String, packageDir: String) {
        val directoryPackage = ArchivedApp.packageNameOfDir(packageDir)
        val foundPackage = when {
            !ArchivedApp.manifestMatchesPackageDir(metaInfo, packageDir) -> metaInfo.packageInfo?.packageName
            targetPackage != directoryPackage -> targetPackage
            else -> return
        }
        throw ArchivePackageMismatchException(foundPackage.orEmpty(), directoryPackage)
    }

    /**
     * @param checkPermissions the caller will restore permissions and SSAID. A manifest that
     *   records [MetaInfoHelper.SIDE_STATE_SAVED] then requires a readable permissions.json.
     * @param readPermissions null when the file does not exist; throws when it cannot be parsed.
     *   A manifest without a permissions state then restores with a warning instead of failing.
     * @param targetUserId the user restored into. Selected extra item targets must lie in the
     *   [ExtraItemTargets] domain of this user and of the package named by [packageDir].
     * @param allowLegacyApk a digest manifest whose `{size}-{digest}` descriptor cannot be read
     *   may use `{size}` of the same version. Only a restore that verifies the extracted APKs
     *   against the digest may set it; the commit check of a new snapshot must not.
     * @param isCancelled checked before each payload is verified; true throws
     *   [PreflightCancelledException]. [verifyFile] stops the same way by throwing
     *   [Md5CancelledException].
     */
    fun prepare(
        metaInfo: MetaInfo,
        archiveDir: String,
        packageDir: String,
        selectedTypes: Set<String>?,
        needInstallApk: Boolean,
        readItem: (String, String) -> MetaDataItem,
        verifyFile: (MetaDataItem, String) -> Boolean,
        checkPermissions: Boolean = false,
        readPermissions: (String) -> List<MetaPermission>? = { null },
        targetUserId: Int = metaInfo.userId,
        allowLegacyApk: Boolean = false,
        isCancelled: () -> Boolean = { false },
    ): PreparedRestore {
        fun read(name: String, dir: String): MetaDataItem = try {
            childPath(dir, name)
            readItem(name, dir)
        } catch (e: Exception) {
            throw ArchiveValidationException("$dir/$name", e)
        }

        // Legacy manifests reference apk.json even though APK metadata is shared outside
        // the snapshot. Missing ordinary descriptors must never silently remove an item.
        val declaredItems = metaInfo.dataItems ?: throw ArchiveValidationException(archiveDir)
        val ordinaryItems = declaredItems.filter { it != "apk.json" }.map { name ->
            read(name, archiveDir).also {
                if (it.name !in CompressItems.all || it.name == CompressItems.COMPRESS_ITEM_APK ||
                    name != "${it.name}.json") {
                    throw ArchiveValidationException("$archiveDir/$name")
                }
            }
        }
        val declaredItemNames = declaredItems.toSet()
        val extras = metaInfo.extraItems.orEmpty().map { (name, target) ->
            if (name in declaredItemNames) throw ArchiveValidationException("$archiveDir/$name")
            val path = Paths.get(target).normalize()
            if (!path.isAbsolute || path.parent == null) throw ArchiveValidationException(target)
            read(name, archiveDir) to target
        }.toMap()
        val availableTypes = ordinaryItems.map { it.name }.toSet() +
            extras.keys.map { it.name } + CompressItems.COMPRESS_ITEM_APK
        if (selectedTypes != null && !availableTypes.containsAll(selectedTypes)) {
            throw ArchiveValidationException(archiveDir)
        }
        val items = ordinaryItems.filter { selectedTypes == null || it.name in selectedTypes }.toMutableList()
        val selectedExtras = extras.filterKeys { selectedTypes == null || it.name in selectedTypes }
        val packageName = ArchivedApp.packageNameOfDir(packageDir)
        selectedExtras.forEach { (item, target) ->
            if (ExtraItemTargets.check(target, targetUserId, packageName, archiveDir) != null) {
                throw ArchiveValidationException(target, extraItemName = item.name)
            }
        }

        fun verify(item: MetaDataItem, dir: String) {
            if (isCancelled()) throw PreflightCancelledException()
            try {
                childPath(dir, item.file)
                if (item.md5.isNullOrBlank() || item.targetSize < 0 || !verifyFile(item, dir)) {
                    throw ArchiveValidationException("$dir/${item.file}")
                }
            } catch (e: ArchiveValidationException) {
                throw e
            } catch (e: Md5CancelledException) {
                throw PreflightCancelledException().apply { initCause(e) }
            } catch (e: Exception) {
                throw ArchiveValidationException("$dir/${item.file}", e)
            }
        }
        items.forEach { verify(it, archiveDir) }
        selectedExtras.keys.forEach { verify(it, archiveDir) }
        val checkApk = needInstallApk || selectedTypes?.contains(CompressItems.COMPRESS_ITEM_APK) == true ||
            (selectedTypes == null && "apk.json" in declaredItems)
        if (checkApk) {
            val packageInfo = metaInfo.packageInfo ?: throw ArchiveValidationException(archiveDir)
            val apkDir = SharedApks.dir(packageDir, packageInfo.versionCode)
            val apk = try {
                read(SharedApks.descriptorName(packageInfo), apkDir)
            } catch (e: ArchiveValidationException) {
                if (!allowLegacyApk || packageInfo.apkDigest.isNullOrBlank()) throw e
                try {
                    read(SharedApks.legacyDescriptorName(packageInfo), apkDir)
                } catch (_: ArchiveValidationException) {
                    throw e
                }
            }
            apk.name = CompressItems.COMPRESS_ITEM_APK
            verify(apk, apkDir)
            if (needInstallApk) items.add(0, apk)
        }
        if (!checkPermissions) return PreparedRestore(items, selectedExtras)

        val warnings = mutableListOf<RestoreWarning>()
        val permissionsFile = "$archiveDir/${MetaInfoHelper.PERMISSIONS_FILE_NAME}"
        val permissions = when (metaInfo.permissionsState) {
            MetaInfoHelper.SIDE_STATE_READ_FAILED -> {
                warnings += RestoreWarning.PERMISSIONS_NOT_BACKED_UP
                null
            }
            null -> try {
                readPermissions(permissionsFile).also {
                    if (it == null) warnings += RestoreWarning.PERMISSIONS_MISSING
                }
            } catch (_: Exception) {
                warnings += RestoreWarning.PERMISSIONS_UNREADABLE
                null
            }
            else -> readPermissionsChecked(permissionsFile, readPermissions)
                ?: throw ArchiveValidationException(permissionsFile)
        }
        if (metaInfo.ssaidState == MetaInfoHelper.SIDE_STATE_READ_FAILED) {
            warnings += RestoreWarning.SSAID_NOT_BACKED_UP
        }
        return PreparedRestore(items, selectedExtras, permissions, warnings)
    }

    private fun readPermissionsChecked(
        path: String,
        readPermissions: (String) -> List<MetaPermission>?,
    ): List<MetaPermission>? = try {
        readPermissions(path)
    } catch (e: Exception) {
        throw ArchiveValidationException(path, e)
    }

    /**
     * `verifyFile` for [prepare]: the payload is a regular file of the recorded size and md5.
     * The md5 stops with [Md5CancelledException] once [isCancelled] is true.
     */
    fun verifyOnDisk(fs: IFileSystem, isCancelled: () -> Boolean = { false }): (MetaDataItem, String) -> Boolean =
        { item, dir ->
            val path = childPath(dir, item.file)
            fs.fileType(path) == IFileType.TYPE_FILE &&
                fs.length(path) == item.targetSize &&
                FileMd5.of(fs, path, isCancelled).equals(item.md5, ignoreCase = true)
        }

    /** Metadata can name only files inside the declared archive directory. */
    fun childPath(directory: String, child: String): String {
        val root = Paths.get(directory).toAbsolutePath().normalize()
        val path = Paths.get(child)
        val resolved = root.resolve(path).normalize()
        if (child.isBlank() || path.isAbsolute || resolved == root || !resolved.startsWith(root)) {
            throw ArchiveValidationException("$directory/$child")
        }
        return resolved.toString()
    }
}
