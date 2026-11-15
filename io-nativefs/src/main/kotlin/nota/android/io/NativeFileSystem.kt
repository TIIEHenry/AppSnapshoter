package nota.android.io

import androidx.annotation.Keep
import java.io.IOException

/**
 * Directory sizes via POSIX FTS (`st_blocks * 512`).
 *
 * A missing root returns 0. A non-root `FTS_NS` or `FTS_DNR` with `ENOENT`
 * is a child that disappeared during the walk and is skipped. Any other
 * failure throws [IOException]; the message includes the path and errno.
 */
@Keep
object NativeFileSystem {
    init {
        System.loadLibrary("native-filesystem")
    }

    @Throws(IOException::class)
    external fun calculateTreeSize(path: String): Long
}