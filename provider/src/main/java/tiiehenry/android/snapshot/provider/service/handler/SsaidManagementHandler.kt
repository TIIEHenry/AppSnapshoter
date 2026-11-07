package tiiehenry.android.snapshot.provider.service.handler

import android.os.Build
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.RemoteException
import com.android.providers.settings.SettingsState
import com.android.providers.settings.SettingsStateApi26
import com.android.providers.settings.SettingsStateApi31
import snapshot.provider.appmanager.BuildConfig
import tiiehenry.android.snapshot.provider.appmanager.util.LogHelper
import java.io.File

internal class SsaidManagementHandler(private val store: SsaidStore) {

    constructor() : this(SsaidStore(::openSystemState))

    /**
     * Null only when the app has no SSAID. Failures throw [IllegalStateException]: Binder
     * parcels it to the caller, whereas a [RemoteException] from a service method is not
     * carried across and the caller would read an empty reply as "no SSAID".
     */
    fun getPackageSsaidAsUser(packageName: String, uid: Int, userId: Int): String? {
        if (uid < 0) throw IllegalStateException("Invalid uid $uid for $packageName")
        return try {
            store.read(userId, getSsaidName(packageName, uid))
        } catch (e: Exception) {
            throw IllegalStateException("Failed to get ssaid for: $packageName: ${e.message}")
        }
    }

    fun setPackageSsaidAsUser(
        packageName: String,
        uid: Int,
        userId: Int,
        ssaid: String
    ): Boolean {
        return try {
            val persisted = store.write(userId, getSsaidName(packageName, uid), ssaid, packageName)
            if (persisted) {
                LogHelper.i(
                    "SsaidManagement",
                    "setPackageSsaidAsUser",
                    "Successfully set ssaid for $packageName"
                )
            } else {
                LogHelper.e(
                    "SsaidManagement",
                    "setPackageSsaidAsUser",
                    "Failed to persist ssaid for $packageName"
                )
            }
            persisted
        } catch (e: Exception) {
            LogHelper.e(
                "SsaidManagement",
                "setPackageSsaidAsUser",
                "Failed to set ssaid for $packageName: ${e.message}"
            )
            false
        }
    }

    private fun getSsaidName(packageName: String, uid: Int): String {
        return if (packageName == SettingsState.SYSTEM_PACKAGE_NAME) "userkey" else uid.toString()
    }
}

/**
 * Every call re-reads the file into a fresh [SettingsState] under one process-wide lock:
 * system_server also writes `settings_ssaid.xml`, so a state cached across calls would write
 * back stale entries.
 */
internal class SsaidStore(private val openState: (userId: Int, lock: Any) -> SettingsState) {

    fun read(userId: Int, name: String): String? = synchronized(fileLock) {
        openState(userId, fileLock).getSettingLocked(name)?.value
    }

    /** True only once [value] is on disk, or the file already held it. */
    fun write(userId: Int, name: String, value: String, packageName: String): Boolean =
        synchronized(fileLock) {
            val state = openState(userId, fileLock)
            if (state.insertSettingLocked(name, value, null, true, packageName)) {
                state.persistSyncLocked()
            } else {
                // false also means "value unchanged", which needs no write.
                state.getSettingLocked(name)?.value == value
            }
        }

    private companion object {
        val fileLock = Any()
    }
}

/**
 * [SettingsState] needs a looper for delayed writes. [SsaidStore] always writes through
 * [SettingsState.persistSyncLocked], so this thread only backs the constructor and lives as long
 * as the process.
 */
private val ssaidLooper: Looper by lazy {
    HandlerThread("ssaid_handler", Process.THREAD_PRIORITY_BACKGROUND)
        .apply { start() }
        .looper
}

private fun openSystemState(userId: Int, lock: Any): SettingsState {
    val file = File("/data/system/users/$userId/settings_ssaid.xml")
    val key = SettingsState.makeKey(SettingsState.SETTINGS_TYPE_SSAID, userId)
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        SettingsStateApi31(
            lock,
            file,
            key,
            SettingsState.MAX_BYTES_PER_APP_PACKAGE_UNLIMITED,
            ssaidLooper,
            BuildConfig.DEBUG
        )
    } else {
        SettingsStateApi26(
            lock,
            file,
            key,
            SettingsState.MAX_BYTES_PER_APP_PACKAGE_UNLIMITED,
            ssaidLooper,
            BuildConfig.DEBUG
        )
    }
}
