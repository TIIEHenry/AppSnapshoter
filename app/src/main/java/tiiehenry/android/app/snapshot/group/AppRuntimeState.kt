package tiiehenry.android.app.snapshot.group

import tiiehenry.android.app.snapshot.utils.InstallState

/**
 * What the Root service said about an archived app the last time it was asked, resolved off the
 * main thread and published whole. UI reads this instead of querying through [ArchivedApp.appInfo].
 *
 * @property installedVersionCode null when not installed or the version could not be read.
 */
data class AppRuntimeState(
    val installState: InstallState,
    val installedVersionCode: Long? = null,
    val running: Boolean = false,
) {
    companion object {
        /** Not asked yet; shown as unknown (AS-34.1), never as not installed. */
        val UNRESOLVED = AppRuntimeState(InstallState.UNKNOWN)
    }
}
