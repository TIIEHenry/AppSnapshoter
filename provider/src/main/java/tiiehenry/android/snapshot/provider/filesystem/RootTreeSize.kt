package tiiehenry.android.snapshot.provider.filesystem

import java.io.IOException

/**
 * Root-side tree measurement throws a checked [IOException]. Binder only
 * parcels runtime exceptions, so the handler rethrows that same message —
 * path and errno included — as [IllegalStateException].
 */
internal fun rootTreeSize(path: String, measure: (String) -> Long): Long {
    try {
        return measure(path)
    } catch (error: IOException) {
        throw IllegalStateException(error.message, error)
    }
}
