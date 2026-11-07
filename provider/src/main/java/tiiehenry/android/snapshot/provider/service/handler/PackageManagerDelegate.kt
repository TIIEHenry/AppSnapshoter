package tiiehenry.android.snapshot.provider.service.handler

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PackageManagerHidden
import android.content.pm.UserInfo
import android.graphics.Bitmap
import nota.android.io.NativeFileSystem
import tiiehenry.android.snapshot.provider.appmanager.util.LogHelper
import tiiehenry.android.snapshot.provider.appmanager.util.PathHelper
import tiiehenry.android.snapshot.provider.root.RootArgv
import tiiehenry.android.snapshot.provider.root.RootCommand
import tiiehenry.android.snapshot.provider.service.bean.AppDetail
import tiiehenry.android.snapshot.provider.service.bean.AppStorage
import tiiehenry.android.snapshot.provider.service.bean.AppStorageDetail
import tiiehenry.android.snapshot.provider.service.bean.RemoteAppInfo
import tiiehenry.android.snapshot.provider.utils.drawableToBitmap
import java.io.File

/**
 * 包管理委托 - 负责包查询、安装、卸载
 */
internal class PackageManagerDelegate(
    private val mPackageManager: PackageManager,
    private val mPackageManagerHidden: PackageManagerHidden,
    private val mUserManager: android.os.UserManagerHidden
) {

    private val CORE_SYSTEM_PACKAGES = setOf(
        "android",
        "com.android.providers.settings",
        "com.android.providers.media",
        "com.android.providers.telephony",
        "com.android.providers.contacts",
        "com.android.providers.calendar",
        "com.android.shell",
    )

    fun getInstalledAppInfos(): List<RemoteAppInfo> {
        val infos = mutableListOf<RemoteAppInfo>()
        val users = mUserManager.users
        users.forEach { user ->
            val installedPackagesAsUser =
                mPackageManagerHidden.getInstalledPackagesAsUser(0, user.id)
            installedPackagesAsUser.removeIf { it.packageName in CORE_SYSTEM_PACKAGES }
            infos.addAll(installedPackagesAsUser.map {
                RemoteAppInfo(
                    packageName = it.packageName,
                    userId = user.id,
                    detail = AppDetail(
                        uid = it.applicationInfo?.uid ?: 0,
                        label = it.applicationInfo?.loadLabel(mPackageManager).toString(),
                        versionName = it.versionName ?: "",
                        versionCode = it.longVersionCode,
                        flags = it.applicationInfo?.flags ?: 0,
                        firstInstallTime = it.firstInstallTime,
                        lastUpdateTime = it.lastUpdateTime
                    )
                )
            })
        }
        return infos
    }

    fun getInstalledPackageNames(flags: Int, userId: Int): List<String> =
        mPackageManagerHidden.getInstalledPackagesAsUser(flags, userId)
            .map { it.packageName }
            .filter { it !in CORE_SYSTEM_PACKAGES }

    fun getInstalledAppStorages(): List<AppStorage> {
        val packages = mutableListOf<Pair<Int, PackageInfo>>()
        val storages = mutableListOf<AppStorage>()
        val users = mUserManager.users
        users.forEach { user ->
            packages.addAll(
                mPackageManagerHidden.getInstalledPackagesAsUser(0, user.id)
                    .map { user.id to it })
        }
        storages.addAll(packages.map { (userId, item) ->
            val apkBytes = runCatching {
                item.applicationInfo?.sourceDir?.let { path -> File(path).parent }
                    ?.let { path -> directoryBytes(path) }
            }.getOrNull() ?: 0
            val userBytes = directoryBytes(PathHelper.getAppUserDir(userId, item.packageName))
            val userDeBytes = directoryBytes(PathHelper.getAppUserDeDir(userId, item.packageName))
            val dataBytes = directoryBytes(PathHelper.getAppDataDir(userId, item.packageName))
            val obbBytes = directoryBytes(PathHelper.getAppObbDir(userId, item.packageName))
            val mediaBytes = directoryBytes(PathHelper.getAppMediaDir(userId, item.packageName))
            AppStorage(
                packageName = item.packageName,
                userId = userId,
                detail = AppStorageDetail(
                    apkBytes = apkBytes,
                    internalDataBytes = userBytes + userDeBytes,
                    externalDataBytes = dataBytes,
                    additionalDataBytes = obbBytes + mediaBytes,
                )
            )
        })
        return storages
    }

    private fun directoryBytes(path: String): Long {
        return try {
            NativeFileSystem.calculateTreeSize(path)
        } catch (error: Exception) {
            // One unreadable tree must not drop sizes for every other package.
            LogHelper.e(
                "PackageManagerDelegate",
                "getInstalledAppStorages",
                "tree size failed for $path: ${error.message}"
            )
            0L
        }
    }

    fun getUsers(): List<UserInfo> {
        return mUserManager.users
    }

    fun getPackageSourceDir(packageName: String, userId: Int): List<String> {
        val sourceDirList = mutableListOf<String>()
        val packageInfo = mPackageManagerHidden.getPackageInfoAsUser(packageName, 0, userId)
        packageInfo.applicationInfo?.sourceDir?.also { sourceDirList.add(it) }
        val splitSourceDirs = packageInfo.applicationInfo?.splitSourceDirs
        if (!splitSourceDirs.isNullOrEmpty()) for (i in splitSourceDirs) sourceDirList.add(i)
        return sourceDirList
    }

    fun getPackageInfo(packageName: String, flags: Int, userId: Int): PackageInfo? {
        return try {
            mPackageManagerHidden.getPackageInfoAsUser(packageName, flags, userId)
        } catch (e: Exception) {
            LogHelper.e(
                "SnapshotRootService",
                "getPackageInfo",
                "Failed to get package info: $packageName: ${e.message}"
            )
            null
        }
    }

    fun getApplicationInfo(
        packageName: String,
        flags: Int,
        userId: Int
    ): ApplicationInfo? {
        return try {
            mPackageManagerHidden.getApplicationInfoAsUser(packageName, flags, userId)
        } catch (e: Exception) {
            LogHelper.e(
                "SnapshotRootService",
                "getApplicationInfo",
                "Failed to get application info: $packageName: ${e.message}"
            )
            null
        }
    }

    fun loadLabel(packageName: String, userId: Int): String? {
        return try {
            val appInfo = mPackageManagerHidden.getApplicationInfoAsUser(packageName, 0, userId)
            appInfo?.loadLabel(mPackageManager)?.toString() ?: packageName
        } catch (e: Exception) {
            LogHelper.e(
                "SnapshotRootService",
                "loadLabel",
                "Failed to load label: $packageName: ${e.message}"
            )
            null
        }
    }

    fun loadIcon(packageName: String, userId: Int): Bitmap? {
        return try {
            val appInfo = mPackageManagerHidden.getApplicationInfoAsUser(packageName, 0, userId)
            val drawable = appInfo?.loadIcon(mPackageManager)
            drawableToBitmap(drawable)
        } catch (e: Exception) {
            throw IllegalStateException("Failed to load icon: $packageName: ${e.message}")
        }
    }

    fun isInstalled(packageName: String, userId: Int): Boolean {
        return try {
            mPackageManagerHidden.getPackageInfoAsUser(
                packageName,
                PackageManager.GET_META_DATA,
                userId
            )
            true
        } catch (e: Exception) {
            false
        }
    }

    fun installApk(file: String, userId: Int): Boolean {
        return try {
            val result = RootCommand.run(RootArgv.pmInstall(userId, file), INSTALL_TIMEOUT_SECONDS)
            if (result.isSuccess) {
                LogHelper.i(
                    "SnapshotRootService",
                    "installApk",
                    "Successfully installed APK: $file"
                )
                true
            } else {
                LogHelper.e(
                    "SnapshotRootService",
                    "installApk",
                    "Failed to install APK: $file, exit ${result.code}: ${result.output}"
                )
                false
            }
        } catch (e: Exception) {
            LogHelper.e("SnapshotRootService", "installApk", "Error: ${e.message}")
            false
        }
    }

    fun installApks(files: List<String>, userId: Int): Boolean {
        if (files.isEmpty()) {
            LogHelper.e("SnapshotRootService", "installApks", "Files list is empty")
            return false
        }
        return try {
            val create = RootCommand.run(RootArgv.pmInstallCreate(userId), INSTALL_TIMEOUT_SECONDS)
            if (!create.isSuccess) {
                throw Exception("Failed to create install session: ${create.output}")
            }
            val sessionId = RootArgv.parseInstallSessionId(create.output)
            if (sessionId == null) {
                LogHelper.e(
                    "SnapshotRootService",
                    "installApks",
                    "Failed to get session ID from output: ${create.output}"
                )
                return false
            }
            for ((index, filePath) in files.withIndex()) {
                val splitName = if (index == 0) "base" else "split_$index"
                val write = runCatching {
                    RootCommand.run(RootArgv.pmInstallWrite(sessionId, splitName, filePath), INSTALL_TIMEOUT_SECONDS)
                }
                if (write.getOrNull()?.isSuccess != true) {
                    runCatching { RootCommand.run(RootArgv.pmInstallAbandon(sessionId), INSTALL_TIMEOUT_SECONDS) }
                    val reason = write.exceptionOrNull()?.message ?: write.getOrNull()?.output
                    throw Exception("Failed to write APK: $filePath: $reason")
                }
            }
            val commit = RootCommand.run(RootArgv.pmInstallCommit(sessionId), INSTALL_TIMEOUT_SECONDS)
            if (commit.isSuccess) {
                LogHelper.i(
                    "SnapshotRootService",
                    "installApks",
                    "Successfully installed APKs: ${files.joinToString(", ")}"
                )
                true
            } else {
                LogHelper.e(
                    "SnapshotRootService",
                    "installApks",
                    "Failed to install APKs: ${files.joinToString(", ")}, exit ${commit.code}: ${commit.output}"
                )
                false
            }
        } catch (e: Exception) {
            LogHelper.e("SnapshotRootService", "installApks", "Error: ${e.message}")
            false
        }
    }

    fun uninstallApk(packageName: String, userId: Int): Boolean {
        val result = try {
            RootCommand.run(RootArgv.pmUninstall(userId, packageName), 60)
        } catch (e: Exception) {
            LogHelper.e("SnapshotRootService", "uninstallApk", "Error: ${e.message}")
            return false
        }
        if (result.isSuccess) {
            LogHelper.i(
                "SnapshotRootService",
                "uninstallApk",
                "Successfully uninstalled APK: $packageName"
            )
            return true
        } else {
            LogHelper.e(
                "SnapshotRootService",
                "uninstallApk",
                "Failed to uninstall APK: $packageName, Output: ${result.output}, Exit code: ${result.code}"
            )
            return false
        }
    }

    private companion object {
        // A multi-GB APK plus dexopt on slow storage takes minutes; a timeout reports failure
        // while system_server may still finish the install.
        const val INSTALL_TIMEOUT_SECONDS = 1800L
    }
}
