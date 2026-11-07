package tiiehenry.android.app.snapshot.group

sealed class UninstallAppResult {
    data object Success : UninstallAppResult()
    data class Busy(val reason: BusyReason) : UninstallAppResult()
    data object Failed : UninstallAppResult()
}
