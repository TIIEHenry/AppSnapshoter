package tiiehenry.android.snapshot.app

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * UserInfo 的副本类，用于跨进程传递用户信息。作为 `appsList` 的 Map 键，必须不可变且按值比较。
 */
@Parcelize
data class UserInfoHide(
    val id: Int,
    val name: String?
) : Parcelable
