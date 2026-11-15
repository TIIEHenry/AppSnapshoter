package tiiehenry.android.snapshot.provider.service.handler

import android.content.Intent
import android.content.pm.PackageManagerHidden
import tiiehenry.android.snapshot.provider.appmanager.util.LogHelper
import tiiehenry.android.snapshot.provider.root.RootArgv
import tiiehenry.android.snapshot.provider.root.RootCommand

/**
 * 应用启动器。先按用户解析 MAIN/LAUNCHER 组件，再用 `am start -n` 显式启动。
 * `am` 没有 moveTaskToFront 子命令。
 */
internal class AppLauncher(
    private val packageManager: PackageManagerHidden
) {

    fun launchApp(packageName: String, userId: Int): Boolean {
        val component = launcherComponent(packageName, userId)
        if (component == null) {
            LogHelper.e(
                "SnapshotRootService",
                "launchApp",
                "No launcher activity for $packageName user=$userId"
            )
            return false
        }
        val result = try {
            RootCommand.run(
                RootArgv.amStartLauncher(userId, component.first, component.second),
                30
            )
        } catch (e: Exception) {
            throw IllegalStateException("Failed to launch app: $packageName: ${e.message}")
        }
        val accepted = result.isSuccess && RootArgv.amStartAccepted(result.output)
        if (!accepted) {
            LogHelper.e(
                "SnapshotRootService",
                "launchApp",
                "am start failed for $packageName, exit ${result.code}: ${result.output}"
            )
        }
        return accepted
    }

    /**
     * flags 为 0，不含 `MATCH_DEFAULT_ONLY`，因此只有 MAIN/LAUNCHER、没有 DEFAULT 的过滤器也能命中。
     * 查不到返回 null。
     */
    private fun launcherComponent(packageName: String, userId: Int): Pair<String, String>? {
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setPackage(packageName)
        val resolved = try {
            packageManager.queryIntentActivitiesAsUser(intent, 0, userId)
        } catch (e: Exception) {
            throw IllegalStateException("Failed to resolve launcher: $packageName: ${e.message}")
        }
        val activity = resolved?.firstOrNull()?.activityInfo ?: return null
        val className = activity.name
        if (activity.packageName != packageName || className.isNullOrEmpty()) return null
        return packageName to className
    }
}
