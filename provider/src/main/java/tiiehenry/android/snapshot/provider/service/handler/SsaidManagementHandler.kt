package tiiehenry.android.snapshot.provider.service.handler

import android.os.RemoteException
import tiiehenry.android.snapshot.provider.appmanager.util.LogHelper
import java.io.File

internal class SsaidManagementHandler(private val store: SsaidStore) {

    constructor() : this(SsaidStore { userId -> SystemSsaidFile(File("/data/system/users/$userId/settings_ssaid.xml")) })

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
            store.write(userId, getSsaidName(packageName, uid), ssaid, packageName)
            LogHelper.i(
                "SsaidManagement",
                "setPackageSsaidAsUser",
                "Successfully set ssaid for $packageName"
            )
            true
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
        return if (packageName == SYSTEM_PACKAGE_NAME) "userkey" else uid.toString()
    }

    private companion object {
        const val SYSTEM_PACKAGE_NAME = "android"
    }
}

/**
 * Every call re-reads the file under one process-wide lock: system_server also writes
 * `settings_ssaid.xml`, so content cached across calls would write back stale entries.
 */
internal class SsaidStore(private val fileOf: (userId: Int) -> SsaidFile) {

    fun read(userId: Int, name: String): String? = synchronized(fileLock) {
        fileOf(userId).read()?.let { SsaidXml.read(it, name) }
    }

    /** Returns once [value] is on disk, or the file already held it; throws otherwise. */
    fun write(userId: Int, name: String, value: String, packageName: String): Unit = synchronized(fileLock) {
        val file = fileOf(userId)
        val updated = SsaidXml.put(file.read(), name, value, packageName, file.binaryWhenNew) ?: return
        file.replace(updated)
    }

    private companion object {
        val fileLock = Any()
    }
}
