package tiiehenry.android.app.snapshot.archive

import com.tencent.mmkv.MMKV

/**
 * Per device, never in the synced group directory: the key is a local `/data/app` path.
 * An app update installs under a new path, so stale keys are never hit again; they are
 * dropped when the store grows past [MAX_ENTRIES].
 */
object MmkvApkDigestCache : ApkDigestCache {
    private const val MMKV_ID = "apk-digest"
    private const val MAX_ENTRIES = 2000L

    private val mmkv: MMKV by lazy { MMKV.mmkvWithID(MMKV_ID) }

    override fun get(key: String): String? = mmkv.decodeString(key)

    override fun put(key: String, md5: String) {
        if (mmkv.count() >= MAX_ENTRIES) mmkv.clearAll()
        mmkv.encode(key, md5)
    }
}
