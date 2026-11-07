package tiiehenry.android.snapshot.provider.service.bean

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * `RemoteAppInfo` 的详情
 */
@Parcelize
data class AppDetail(
    val uid: Int = 0,
    val label: String = "",
    val versionName: String = "",
    val versionCode: Long = 0L,
    val flags: Int = 0,
    val firstInstallTime: Long = 0L,
    val lastUpdateTime: Long = 0L
) : Parcelable