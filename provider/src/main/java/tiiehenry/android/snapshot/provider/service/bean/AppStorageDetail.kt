package tiiehenry.android.snapshot.provider.service.bean

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * 应用各部分的存储占用
 */
@Parcelize
data class AppStorageDetail(
    val apkBytes: Long = 0L,
    val internalDataBytes: Long = 0L,
    val externalDataBytes: Long = 0L,
    val additionalDataBytes: Long = 0L
) : Parcelable