package tiiehenry.android.snapshot.provider.service.bean

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * Root 服务 `getInstalledAppStorages` 的线格式
 */
@Parcelize
data class AppStorage(
    val packageName: String,
    val userId: Int,
    val detail: AppStorageDetail
) : Parcelable