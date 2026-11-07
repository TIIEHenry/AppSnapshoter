package nota.android.io

import androidx.annotation.Keep

@Keep
object NativeFileSystem {
    init {
        System.loadLibrary("native-filesystem")
    }

    external fun calculateTreeSize(path: String): Long
}