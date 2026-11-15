package tiiehenry.android.app.snapshot.utils

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.net.Uri
import android.os.Process
import android.os.UserHandle
import android.provider.Settings
import android.widget.Toast
import tiiehenry.android.app.snapshot.R

object AppDetailsLauncher {
    fun open(context: Context, packageName: String, userId: Int) {
        val processUserId = userIdFromUid(Process.myUid())
        val launcherApps = context.getSystemService(LauncherApps::class.java)
        val profiles: List<UserHandle> = try {
            launcherApps?.profiles.orEmpty()
        } catch (e: Exception) {
            emptyList()
        }
        val reachable = profiles.mapNotNull { userIdFromHandleText(it.toString()) }.toSet()
        when (resolveAppDetailsRoute(userId, processUserId, reachable)) {
            AppDetailsRoute.CurrentUser -> openForCurrentUser(context, packageName)
            AppDetailsRoute.SameGroupProfile ->
                openForProfile(context, launcherApps, profiles, packageName, userId)
            AppDetailsRoute.Unreachable -> showUnreachable(context)
        }
    }

    private fun openForCurrentUser(context: Context, packageName: String) {
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            intent.data = Uri.fromParts("package", packageName, null)
            context.startActivity(intent)
        } catch (e: Exception) {
            try {
                context.startActivity(Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS))
            } catch (ex: Exception) {
                Toast.makeText(context, R.string.archive_cannot_open_app_details, Toast.LENGTH_SHORT)
                    .show()
            }
        }
    }

    /**
     * 句柄用 [LauncherApps.getProfiles] 里对上 [userId] 的那一个。
     * `UserHandle.of` 与 `getIdentifier` 是 SystemApi，不在 app 的编译 SDK 里。
     */
    private fun openForProfile(
        context: Context,
        launcherApps: LauncherApps?,
        profiles: List<UserHandle>,
        packageName: String,
        userId: Int,
    ) {
        val user = profiles.firstOrNull { userIdFromHandleText(it.toString()) == userId }
        if (launcherApps == null || user == null) {
            showUnreachable(context)
            return
        }
        try {
            val component = try {
                launcherApps.getActivityList(packageName, user)?.firstOrNull()?.componentName
            } catch (e: Exception) {
                null
            } ?: ComponentName(packageName, packageName)
            launcherApps.startAppDetailsActivity(component, user, null, null)
        } catch (e: Exception) {
            showUnreachable(context)
        }
    }

    private fun showUnreachable(context: Context) {
        Toast.makeText(context, R.string.app_details_user_unreachable, Toast.LENGTH_SHORT).show()
    }
}

internal enum class AppDetailsRoute {
    CurrentUser,
    SameGroupProfile,
    Unreachable,
}

/** 与 `UserHandle.PER_USER_RANGE` 相同。该常量是 hide，app 的 SDK 里没有。 */
internal const val ANDROID_PER_USER_RANGE = 100_000

internal fun userIdFromUid(uid: Int): Int = uid / ANDROID_PER_USER_RANGE

/** `UserHandle.toString()` 为 `UserHandle{id}`。`getIdentifier` 是 SystemApi，app 编译期看不到。 */
internal fun userIdFromHandleText(text: String): Int? {
    val prefix = "UserHandle{"
    if (!text.startsWith(prefix) || !text.endsWith("}")) return null
    return text.substring(prefix.length, text.length - 1).toIntOrNull()
}

internal fun resolveAppDetailsRoute(
    targetUserId: Int,
    processUserId: Int,
    reachableProfileUserIds: Set<Int>,
): AppDetailsRoute = when {
    targetUserId == processUserId -> AppDetailsRoute.CurrentUser
    targetUserId in reachableProfileUserIds -> AppDetailsRoute.SameGroupProfile
    else -> AppDetailsRoute.Unreachable
}
