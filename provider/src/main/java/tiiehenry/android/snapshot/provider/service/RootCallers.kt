package tiiehenry.android.snapshot.provider.service

/**
 * libsu's RootService does not check who binds. The binder only reaches this
 * app today, but it runs as root, so every call is checked again.
 */
internal object RootCallers {
    fun isAllowed(callingUid: Int, appUid: Int): Boolean = callingUid == appUid

    fun require(callingUid: Int, appUid: Int) {
        if (!isAllowed(callingUid, appUid)) {
            throw SecurityException("uid $callingUid may not call the root service of uid $appUid")
        }
    }
}
