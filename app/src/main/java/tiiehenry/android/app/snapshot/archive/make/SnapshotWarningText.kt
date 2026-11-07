package tiiehenry.android.app.snapshot.archive.make

import android.content.Context
import androidx.annotation.StringRes
import tiiehenry.android.app.snapshot.R

@StringRes
fun SnapshotWarning.messageRes(): Int = when (this) {
    SnapshotWarning.SSAID_READ_FAILED -> R.string.snapshot_warning_ssaid_read_failed
    SnapshotWarning.PERMISSIONS_READ_FAILED -> R.string.snapshot_warning_permissions_read_failed
    SnapshotWarning.UNINSTALL_FAILED -> R.string.snapshot_warning_uninstall_failed
}

/** 每条告警一行。 */
fun snapshotWarningsText(context: Context, warnings: List<SnapshotWarning>): String =
    warnings.joinToString("\n") { context.getString(it.messageRes()) }

/** 成功文案后接告警，没有告警时原样返回。 */
fun withWarningLines(message: String, warningLines: String): String =
    if (warningLines.isEmpty()) message else "$message\n$warningLines"
