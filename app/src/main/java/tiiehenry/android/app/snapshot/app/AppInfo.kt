package tiiehenry.android.app.snapshot.app

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.appcompat.content.res.AppCompatResources
import tiiehenry.android.app.snapshot.SnapshotApp
import tiiehenry.android.app.snapshot.utils.ApksUtil
import tiiehenry.android.app.snapshot.utils.InstallState
import tiiehenry.android.app.snapshot.utils.drawableToBitmap
import tiiehenry.android.app.snapshot.utils.installStateOf
import tiiehenry.android.snapshot.app.AppPermission
import tiiehenry.android.snapshot.app.IAppManager
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.fs.IFileType
import java.io.IOException
import java.util.zip.ZipFile

data class AppInfo(
    val fs: IFileSystem,
    val appManager: IAppManager,
    val packageName: String,
    val userId: Int = 0,
    val versionName: String? = null,
    val versionCode: Long = 0,
) {
    var archiveLabel: String? = null
    var packageInfo: PackageInfo? = null

    companion object {
        fun from(packageInfo: PackageInfo): AppInfo {
            return AppInfo(
                SnapshotApp.getInstance().fileSystem,
                SnapshotApp.getInstance().appManager,
                packageInfo.packageName,
                (packageInfo.applicationInfo?.uid ?: 0) / 100000,
                packageInfo.versionName,
                packageInfo.longVersionCode
            ).apply {
                this.packageInfo = packageInfo
            }
        }
    }

    var archiveIconFile: String? = null
    val icon: Bitmap by lazy {
        loadIconOrNull() ?: drawableToBitmap(
            AppCompatResources.getDrawable(
                SnapshotApp.getContext(),
                android.R.drawable.sym_def_app_icon
            )!!
        )!!.also {
            Log.w("AppInfo", "Using default icon for $packageName")
        }
    }


    /** 系统图标，取不到再用分组目录里的图标；都没有时返回 null，不回退默认图标。 */
    fun loadIconOrNull(): Bitmap? {
        Log.d("AppInfo", "Loading icon for $packageName, archiveIconFile: $archiveIconFile")
        loadIcon(appManager)?.let {
            Log.d("AppInfo", "Loaded system icon for $packageName")
            return it
        }
        return archiveIconFile?.let { loadArchiveIcon(fs, it) }?.also {
            Log.d("AppInfo", "Loaded archive icon for $packageName")
        }
    }

    @Volatile
    private var resolvedLabel: String? = null

    /** 查不到安装状态或系统名称时不缓存回退值，Root 服务重连后下次读取取回系统名称。 */
    val label: String
        get() = resolvedLabel ?: resolveLabel()

    private fun resolveLabel(): String {
        val state = installStateOf { appManager.isInstalled(packageName, userId) }
        val system = if (state == InstallState.INSTALLED) {
            runCatching { appManager.loadLabel(packageName, userId) }.getOrNull()
        } else null
        val label = system ?: archiveLabel ?: packageName
        if (system != null || state == InstallState.NOT_INSTALLED) resolvedLabel = label
        return label
    }

    fun loadArchiveIcon(fs: IFileSystem, path: String): Bitmap? {
        if (fs.fileType(path) != IFileType.TYPE_FILE) {
            return null
        }
        val fileDescriptor = fs.openFile(path, ParcelFileDescriptor.MODE_READ_ONLY)
        fileDescriptor.use {
            try {
                return BitmapFactory.decodeFileDescriptor(fileDescriptor.fileDescriptor)
            } catch (e: Exception) {
                e.printStackTrace()
                return null
            }
        }
    }

    fun loadIcon(appManager: IAppManager): Bitmap? {
        try {
            return appManager.loadIcon(packageName, userId)
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return null
    }

    /** 未安装或查不到时为 null。 */
    fun loadLabel(appManager: IAppManager): String? {
        if (installStateOf { appManager.isInstalled(packageName, userId) } != InstallState.INSTALLED) return null
        return appManager.loadLabel(packageName, userId)
    }

    fun getApplicationInfo(appManager: IAppManager): ApplicationInfo? {
        return appManager.getApplicationInfo(packageName, PackageManager.GET_META_DATA, userId)
    }

    fun getPackageInfo(appManager: IAppManager): PackageInfo? {
        return appManager.getPackageInfo(packageName, PackageManager.GET_META_DATA, userId)
    }

    fun getPermissions(appManager: IAppManager): List<AppPermission> {
        return appManager.getPermissions(packageName, userId) ?: emptyList()
    }

    val isSystemApp: Boolean by lazy {
        val appInfo = getApplicationInfo(appManager)
        appInfo != null && (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
    }

    /**
     * 检查应用是否是Xposed模块
     */
    internal var forceXposedModule: Boolean? = null

    val isXposedModule: Boolean by lazy {
        forceXposedModule ?: readXposedModuleFlag()
    }

    private fun readXposedModuleFlag(): Boolean {
        val applicationInfo = getApplicationInfo(appManager) ?: return false
        val legacy = try {
            val metaData = applicationInfo.metaData
            metaData?.containsKey("xposedminversion") == true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
        return legacy || isModernModules(applicationInfo)
    }

    private fun isModernModules(info: ApplicationInfo): Boolean {
        for (apk in ApksUtil.installedApkPaths(info)) {
            try {
                ZipFile(apk).use { zip ->
                    if (zip.getEntry("META-INF/xposed/java_init.list") != null) {
                        return true
                    }
                }
            } catch (ignored: IOException) {
            }
        }
        return false
    }

    /**
     * 获取应用的用户数据目录 (/data/user/[userId]/[packageName])
     */
    fun getUserDir(): String {
        return getPackageUserDir(userId)
    }

    /**
     * 获取应用的用户DE数据目录 (/data/user_de/[userId]/[packageName])
     */
    fun getUserDeDir(): String {
        return getPackageUserDeDir(userId)
    }

    /**
     * 获取应用的OBB目录 (/sdcard/Android/obb/[packageName])
     */
    fun getPackageObbDir(): String {
        return getPackageObbDir(userId)
    }

    fun getDataMediaDir(): String = "/data/media"

    fun getPackageMediaDir(): String {
        return "${getDataMediaDir()}/${userId}/Android/media/$packageName"
    }

    fun getPackageDataDir(): String = getPackageDataDir(userId)

    fun getPackageUserDir(userId: Int): String = "/data/user/${userId}/$packageName"
    fun getPackageUserDeDir(userId: Int): String = "/data/user_de/${userId}/$packageName"
    fun getPackageDataDir(userId: Int): String =
        "${getDataMediaDir()}/${userId}/Android/data/$packageName"

    fun getPackageObbDir(userId: Int): String =
        "${getDataMediaDir()}/${userId}/Android/obb/$packageName"

}
