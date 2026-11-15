package tiiehenry.android.snapshot.provider.service.handler

import nota.lang.reflect.ReflectionCache
import java.lang.reflect.Method

private const val GET_OPS_FOR_PACKAGE = "getOpsForPackage"

/**
 * Android 9 only has `getOpsForPackage(int, String, int[])`. The `String[]`
 * overload was added in Android 10. A null third argument asks for every op.
 * [ReflectionCache] keeps whichever overload was found.
 */
internal fun getOpsForPackageMethod(opsClass: Class<*>): Method {
    val reflection = ReflectionCache.build()
    try {
        return reflection.getMethod(
            opsClass,
            GET_OPS_FOR_PACKAGE,
            Int::class.java,
            String::class.java,
            Array<String>::class.java
        ) ?: throw NoSuchMethodException(GET_OPS_FOR_PACKAGE)
    } catch (missing: NoSuchMethodException) {
        val fallback = reflection.getMethod(
            opsClass,
            GET_OPS_FOR_PACKAGE,
            Int::class.java,
            String::class.java,
            IntArray::class.java
        )
        if (fallback != null) return fallback
        val failure = NoSuchMethodException(GET_OPS_FOR_PACKAGE)
        failure.initCause(missing)
        throw failure
    }
}
