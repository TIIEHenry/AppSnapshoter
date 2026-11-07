package tiiehenry.android.snapshot.fs

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * Result of a root-side tar extraction. [code] is a [CompressErrorCode]; on failure [message]
 * carries the reason, including the head of tar's stderr when tar itself failed.
 */
@Parcelize
data class TarExtractResult(val code: Int, val message: String) : Parcelable {
    val isOk: Boolean get() = code == CompressErrorCode.OK

    companion object {
        @JvmField
        val OK = TarExtractResult(CompressErrorCode.OK, "")
    }
}
