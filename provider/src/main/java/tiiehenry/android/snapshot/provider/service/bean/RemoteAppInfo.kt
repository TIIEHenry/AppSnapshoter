package tiiehenry.android.snapshot.provider.service.bean

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * Root 服务 `getInstalledAppInfos` 的线格式；与 app 的领域 `AppInfo` 无关
 */
@Parcelize
data class RemoteAppInfo(
    val packageName: String,
    val userId: Int,
    val detail: AppDetail
) : Parcelable