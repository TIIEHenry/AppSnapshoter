package tiiehenry.android.app.snapshot.archive.manage

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tiiehenry.android.app.snapshot.SnapshotApp
import tiiehenry.android.app.snapshot.archive.ArchiveItem
import tiiehenry.android.app.snapshot.archive.ManifestUpdate
import tiiehenry.android.app.snapshot.archive.PackageDirLayout
import tiiehenry.android.app.snapshot.archive.SharedApkKey
import tiiehenry.android.app.snapshot.archive.SharedApks
import tiiehenry.android.app.snapshot.archive.sharedApksReferencedOnDisk
import tiiehenry.android.app.snapshot.archive.SnapshotManifests
import tiiehenry.android.app.snapshot.archive.make.StagedSharedApk
import tiiehenry.android.app.snapshot.archive.readSnapshotManifest
import tiiehenry.android.app.snapshot.archive.sharedApkReferencedOnDisk
import tiiehenry.android.app.snapshot.group.SnapGroup
import tiiehenry.android.app.snapshot.group.ArchivedApp
import tiiehenry.android.app.snapshot.instance.InstanceCatalog
import tiiehenry.android.app.snapshot.repository.AppDataRepository
import tiiehenry.android.snapshot.file.IFileSystem
import kotlin.io.path.absolutePathString
import java.nio.file.Paths

/**
 * 存档管理类
 * 负责存档的删除、清理等操作
 */
object ArchiveManager {

    private const val TAG = "ArchiveManager"

    /**
     * 删除单个存档
     * @param item 应用快照项
     * @param archiveItem 要删除的存档项
     * @return 包目录被占用时 [ArchiveMutation.Busy]；磁盘上的清单已锁定时 [ArchiveMutation.Locked]；
     *   否则是否删除成功。锁定状态在包级锁内从磁盘重读，不看 [archiveItem] 里可能过期的副本。
     */
    suspend fun deleteArchive(
        item: ArchivedApp,
        archiveItem: ArchiveItem,
        packageOpHeld: Boolean = false,
        reclaim: SharedApkReclaim? = null,
    ): ArchiveMutation = AppDataRepository.getInstance().packageOpGuard.withPackageOp(
        item.packageDir,
        busy = ArchiveMutation.Busy,
        alreadyHeld = packageOpHeld,
    ) {
        withContext(Dispatchers.IO) {
            deleteUnlockedSnapshot(SnapshotApp.getInstance().fileSystem, archiveItem.path) {
                if (reclaim != null) reclaim.add(archiveItem) else cleanupArchivedApks(item, archiveItem)
            }
        }
    }

    /**
     * Reclaims the shared APKs collected by [deleteArchive] calls that passed [reclaim], with one
     * scan of the package directory. The caller still holds the package op.
     */
    suspend fun reclaimSharedApks(reclaim: SharedApkReclaim): Unit = withContext(Dispatchers.IO) {
        try {
            deleteSharedApksIfUnreferenced(SnapshotApp.getInstance().fileSystem, reclaim.packageDir, reclaim.keys)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    /**
     * 清理已归档的APK文件
     * @param item 应用快照项
     * @param archiveItem 存档项
     */
    private fun cleanupArchivedApks(item: ArchivedApp, archiveItem: ArchiveItem) {
        val packageInfo = archiveItem.metaInfo.packageInfo ?: return
        deleteSharedApkIfUnreferenced(
            SnapshotApp.getInstance().fileSystem,
            item.packageDir,
            packageInfo.versionCode,
            SharedApks.stem(packageInfo),
            packageInfo.size,
        )
    }

    /**
     * A snapshot that was not published may already have moved its new shared APK into
     * `apks/`. Call after its pending directory is deleted, still holding the package op.
     */
    fun discardUnpublishedSharedApk(fs: IFileSystem, packageDir: String, staged: StagedSharedApk?) {
        if (staged == null) return
        try {
            deleteSharedApkIfUnreferenced(fs, packageDir, staged.versionCode, staged.stem, staged.size)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    internal fun deleteSharedApkIfUnreferenced(
        fs: IFileSystem,
        packageDir: String,
        versionCode: Long,
        stem: String,
        size: Long,
    ) = deleteSharedApksIfUnreferenced(fs, packageDir, listOf(SharedApkKey(versionCode, stem, size)))

    internal fun deleteSharedApksIfUnreferenced(fs: IFileSystem, packageDir: String, keys: Collection<SharedApkKey>) {
        if (keys.isEmpty()) return
        val referencedBySnapshot = sharedApksReferencedOnDisk(
            entries = { fs.listDirOrNull(packageDir) },
            manifestOf = { name ->
                readSnapshotManifest(fs, Paths.get(packageDir, name).absolutePathString())
            },
            keys = keys,
        )
        for (key in keys.toSet() - referencedBySnapshot) {
            // If the instance catalog cannot be read, keep the APK: deleting a
            // shared payload that an instance may still need is worse than leaking.
            val referencedByInstance = try {
                InstanceCatalog(fs, packageDir).referencesApk(key.versionCode, key.size)
            } catch (e: Exception) {
                true
            }
            if (!referencedByInstance) deleteSharedApkFiles(fs, packageDir, key.versionCode, key.stem)
        }
    }

    private fun deleteSharedApkFiles(fs: IFileSystem, packageDir: String, versionCode: Long, stem: String) {
        val apkDir = SharedApks.dir(packageDir, versionCode)
        try {
            val names = fs.listDirOrNull(apkDir) ?: return
            val own = names.filter { SharedApks.belongsTo(it, stem) }
            own.forEach { fs.delete(Paths.get(apkDir, it).absolutePathString()) }
            if (apkVersionDirRemovable(names, stem) { fs.listDirOrNull(apkDir) }) {
                fs.delete(apkDir)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    /**
     * Sets the `locked` flag of a committed snapshot through [SnapshotManifests], holding
     * the package op. Null when the package directory is busy.
     */
    suspend fun setArchiveLocked(packageDir: String, archiveItem: ArchiveItem, locked: Boolean): ManifestUpdate? =
        AppDataRepository.getInstance().packageOpGuard.withPackageOp(packageDir, busy = null) {
            withContext(Dispatchers.IO) {
                SnapshotManifests.setLocked(SnapshotApp.getInstance().fileSystem, archiveItem.path, locked)
            }
        }.also { result ->
            if (result is ManifestUpdate.Updated) {
                val locked = result.meta.isLocked
                archiveItem.metaInfo.setLocked(locked)
                val apps = AppDataRepository.getInstance().groupList.value.orEmpty().flatMap { it.apps }
                markArchiveLocked(apps, archiveItem.path, locked)
            }
        }

    /**
     * 清空应用的所有存档（保留图标文件）
     * @param item 应用快照项
     * @return 包目录被占用时 [ArchiveMutation.Busy]，否则是否清空成功
     */
    suspend fun clearAllArchives(item: ArchivedApp, packageOpHeld: Boolean = false): ArchiveMutation =
        mutate(item.packageDir, packageOpHeld) {
        try {
            val fs = SnapshotApp.getInstance().fileSystem
            // 删除存档子目录，但保留图标文件
            val archiveNames = fs.listDir(item.packageDir)
            // Check the directory, not decoded metadata: a corrupt instance.json
            // must not make clear-all delete the shared APKs it still needs.
            val hasInstances = InstanceCatalog(fs, item.packageDir).hasSlots()
            val deleted = mutableListOf<Boolean>()
            val apksPath = Paths.get(item.packageDir, SharedApks.DIR_NAME).absolutePathString()
            fun isKept(name: String, path: String) =
                PackageDirLayout.isReserved(name) || path == item.iconFile
            for (archiveName in archiveNames) {
                val archivePath = Paths.get(item.packageDir, archiveName).absolutePathString()
                // 跳过图标文件，只删除存档目录。跳过的路径不参与成败。
                if (!isKept(archiveName, archivePath)) {
                    deleted += fs.delete(archivePath)
                }
            }
            // Shared APKs go last: a snapshot that failed to delete, or was synced in
            // meanwhile, still needs them.
            if (SharedApks.DIR_NAME in archiveNames && !hasInstances && deleted.all { it } &&
                sharedApksRemovable(fs.listDir(item.packageDir)) {
                    isKept(it, Paths.get(item.packageDir, it).absolutePathString())
                }
            ) {
                deleted += fs.delete(apksPath)
            }
            ArchiveMutation.Done(clearedArchivesSucceeded(deleted))
        } catch (e: Exception) {
            e.printStackTrace()
            ArchiveMutation.Done(false)
        }
    }

    /**
     * 完全删除应用及其所有数据
     * @param item 应用快照项
     * @param group 所属组
     * @return 包目录被占用时 [ArchiveMutation.Busy]；仍有实例槽时 [ArchiveMutation.HasInstances]，
     *   目录和图标都不变；否则是否删除成功
     */
    suspend fun deleteAppCompletely(
        item: ArchivedApp,
        group: SnapGroup,
        packageOpHeld: Boolean = false,
    ): ArchiveMutation = mutate(item.packageDir, packageOpHeld) {
        try {
            deleteAppIfNoInstances(
                SnapshotApp.getInstance().fileSystem,
                item.packageDir,
                item.iconFile,
            )
        } catch (e: Exception) {
            e.printStackTrace()
            ArchiveMutation.Done(false)
        }
    }

    /**
     * 重新加载应用的存档列表
     * @param item 应用快照项
     * @param forceReload 是否强制重新加载
     */
    suspend fun reloadArchives(item: ArchivedApp, forceReload: Boolean = true): Unit = withContext(Dispatchers.IO) {
        try {
            val app = SnapshotApp.getInstance()
            item.loadArchives(app.fileSystem, app.appManager, forceReload)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    /**
     * 获取排序后的存档列表
     * @param item 应用快照项
     * @return 按创建时间降序排列的存档列表
     */
    fun getSortedArchives(item: ArchivedApp): List<ArchiveItem> {
        return item.archives.values.toList().sortedByDescending { it.metaInfo.makeTime }
    }

    /**
     * Serialize archive mutations with instance backup/restore on the same
     * packageDir. Callers already holding the guard (single snapshot, global
     * batch) pass [alreadyHeld] so this does not try to re-enter it.
     * [block] runs on [Dispatchers.IO] whatever the caller's dispatcher: resolving the
     * file system provider on the main thread throws when the root service must reconnect.
     */
    private suspend fun mutate(
        packageDir: String,
        alreadyHeld: Boolean,
        block: suspend () -> ArchiveMutation,
    ): ArchiveMutation = AppDataRepository.getInstance().packageOpGuard.withPackageOp(
        packageDir,
        busy = ArchiveMutation.Busy,
        alreadyHeld = alreadyHeld,
        block = { withContext(Dispatchers.IO) { block() } },
    )
}

/** Shared APKs of snapshots deleted from one package directory, reclaimed together. */
class SharedApkReclaim(val packageDir: String) {
    internal val keys = linkedSetOf<SharedApkKey>()

    internal fun add(archiveItem: ArchiveItem) {
        val pkg = archiveItem.metaInfo.packageInfo ?: return
        keys += SharedApkKey(pkg.versionCode, SharedApks.stem(pkg), pkg.size)
    }
}

/** 删除类操作的结果：包目录被占用时没有执行（[Busy]），与真正删不掉（`Done(false)`）分开。 */
sealed interface ArchiveMutation {
    data object Busy : ArchiveMutation
    /** 磁盘上的清单写着已锁定，没有删除。 */
    data object Locked : ArchiveMutation
    /** 包目录里还有实例槽，或列不出 `instances/`。没有删除任何东西。 */
    data object HasInstances : ArchiveMutation
    data class Done(val success: Boolean) : ArchiveMutation
}

/** 已持锁的调用方（保留策略、时间线批删）不会得到 [ArchiveMutation.Busy]，只看是否成功。 */
val ArchiveMutation.succeeded: Boolean
    get() = (this as? ArchiveMutation.Done)?.success == true

/** A failed filesystem delete leaves its APK references intact. */
internal fun deleteArchiveThenCleanup(delete: () -> Boolean, cleanup: () -> Unit): Boolean {
    val deleted = try { delete() } catch (_: Exception) { false }
    if (deleted) cleanup()
    return deleted
}

/**
 * Deletes one committed snapshot only when its manifest on disk says unlocked. An unreadable
 * manifest is not proof of unlocked, so the snapshot is kept and the delete reported as failed.
 * The caller holds the package op.
 */
internal fun deleteUnlockedSnapshot(fs: IFileSystem, archiveDir: String, cleanup: () -> Unit): ArchiveMutation =
    when (SnapshotManifests.lockedOnDisk(fs, archiveDir)) {
        true -> ArchiveMutation.Locked
        null -> ArchiveMutation.Done(false)
        false -> ArchiveMutation.Done(deleteArchiveThenCleanup({ fs.delete(archiveDir) }, cleanup))
    }

/**
 * After a lock toggle reached disk, every in-memory copy of that snapshot (reloads create new
 * [ArchiveItem]s, and the grid, the popup and the timeline may hold different ones) takes the new value.
 * @return how many copies were updated
 */
internal fun markArchiveLocked(apps: List<ArchivedApp>, archivePath: String, locked: Boolean): Int {
    var updated = 0
    for (app in apps) {
        for (archive in app.archives.values) {
            if (archive.path != archivePath) continue
            archive.metaInfo.setLocked(locked)
            updated++
        }
    }
    return updated
}

/**
 * Whether clear-all may delete `apks/` after removing the snapshots. [remaining] is the
 * package directory listed again; `IFileSystem.listDir` returns an empty list when listing
 * fails, so it must still show `apks/` itself, and every other entry must be kept.
 */
internal fun sharedApksRemovable(remaining: List<String>, isKept: (String) -> Boolean): Boolean =
    SharedApks.DIR_NAME in remaining && remaining.all(isKept)

/**
 * Whether `apks/{versionCode}` may go after deleting [stem]'s files. `IFileSystem.delete` is
 * recursive, so [firstListing] must have held only [stem]'s files and [relist] must read
 * back as an existing empty directory; a null relisting is a failure, not empty.
 */
internal fun apkVersionDirRemovable(firstListing: List<String>, stem: String, relist: () -> List<String>?): Boolean {
    if (firstListing.isEmpty() || !firstListing.all { SharedApks.belongsTo(it, stem) }) return false
    return relist()?.isEmpty() == true
}

/** Empty means nothing had to be deleted, which is success. Any false fails the batch. */
internal fun clearedArchivesSucceeded(deleteResults: List<Boolean>): Boolean = deleteResults.all { it }

/**
 * A directory delete of false fails the removal.
 * An icon inside that directory is already gone when the directory delete succeeds,
 * so a later icon delete is not required.
 * An icon outside the directory succeeds only when that delete also returns true.
 */
internal fun completeAppDeletionSucceeded(
    packageDirDeleted: Boolean,
    iconInsidePackageDir: Boolean,
    iconDeleted: Boolean,
): Boolean {
    if (!packageDirDeleted) return false
    if (iconInsidePackageDir) return true
    return iconDeleted
}

/**
 * Deletes [packageDir] only when it has no instance slot. A slot, or a failed
 * listing of `instances/`, returns [ArchiveMutation.HasInstances] and deletes nothing.
 * With no slots, the directory and an icon outside it follow [completeAppDeletionSucceeded].
 */
internal fun deleteAppIfNoInstances(
    fs: IFileSystem,
    packageDir: String,
    iconFile: String,
): ArchiveMutation {
    if (InstanceCatalog(fs, packageDir).hasSlots()) return ArchiveMutation.HasInstances
    val packageDeleted = fs.delete(packageDir)
    val iconInside = iconResidesInPackageDir(packageDir, iconFile)
    val iconDeleted = if (packageDeleted && !iconInside) fs.delete(iconFile) else true
    return ArchiveMutation.Done(completeAppDeletionSucceeded(packageDeleted, iconInside, iconDeleted))
}

internal fun iconResidesInPackageDir(packageDir: String, iconFile: String): Boolean {
    val root = Paths.get(packageDir).toAbsolutePath().normalize()
    val icon = Paths.get(iconFile).toAbsolutePath().normalize()
    return icon.startsWith(root)
}
