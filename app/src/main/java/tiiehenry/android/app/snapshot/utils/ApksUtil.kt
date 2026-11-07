package tiiehenry.android.app.snapshot.utils

import android.content.pm.ApplicationInfo
import tiiehenry.android.snapshot.file.IFileSystem

/**
 * APK 工具类
 */
object ApksUtil {

    /**
     * 已安装 APK 的路径，主 APK 在前，其后是 split APK。大小、内容摘要和打包都用这一组路径。
     */
    fun installedApkPaths(appInfo: ApplicationInfo): List<String> = installedApkPaths(
        appInfo.publicSourceDir,
        appInfo.sourceDir,
        appInfo.splitPublicSourceDirs,
        appInfo.splitSourceDirs,
    )

    internal fun installedApkPaths(
        publicSourceDir: String?,
        sourceDir: String?,
        splitPublicSourceDirs: Array<String>?,
        splitSourceDirs: Array<String>?,
    ): List<String> = listOfNotNull(publicSourceDir ?: sourceDir) +
        (splitPublicSourceDirs ?: splitSourceDirs).orEmpty()

    /**
     * 计算已安装 APK 的总大小（包含主 APK 和 split APK）
     *
     * @param fs 文件系统接口
     * @param appInfo 应用信息
     * @return APK 总大小（字节）
     */
    fun calculateInstalledApkSize(fs: IFileSystem, appInfo: ApplicationInfo): Long =
        installedApkPaths(appInfo).sumOf { fs.length(it) }
}
