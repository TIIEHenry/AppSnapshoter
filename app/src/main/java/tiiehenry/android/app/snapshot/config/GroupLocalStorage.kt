package tiiehenry.android.app.snapshot.config

import com.tencent.mmkv.MMKV

/**
 * Retires the MMKV of an unregistered group (`group:{id}`: `rootPath`, collapse state, restore
 * records). At unregister time it is only cleared: stale [tiiehenry.android.app.snapshot.group.SnapGroup]
 * objects elsewhere still hold the native handle of that instance, and `MMKV` keeps the handle in a
 * final field, so closing or removing it then would turn their next read or write into a
 * use-after-free. The files are removed at the next process start, before any group object exists.
 */
object GroupLocalStorage {
    private const val KEY_PENDING = "pending_removed_group_storage"

    fun mmapId(groupId: String): String = "group:$groupId"

    fun discard(groupId: String) {
        MMKV.mmkvWithID(mmapId(groupId)).clearAll()
        val global = MMKV.defaultMMKV()
        val pending = global.decodeStringSet(KEY_PENDING, emptySet()).orEmpty()
        global.encode(KEY_PENDING, pending + groupId)
    }

    /** Call in `Application.onCreate` right after `MMKV.initialize`, before any group is created. */
    fun purgeDiscarded() {
        val global = MMKV.defaultMMKV()
        val pending = global.decodeStringSet(KEY_PENDING, emptySet()).orEmpty()
        if (pending.isEmpty()) return
        val remaining = purgeDiscardedGroupStorage(pending, GlobalConfig.groups.toSet()) { id ->
            val mmapId = mmapId(id)
            !MMKV.checkExist(mmapId) || MMKV.removeStorage(mmapId)
        }
        global.encode(KEY_PENDING, remaining)
    }
}

/**
 * @return the ids still to remove next time: a removal that failed. A group registered again
 *   under the same id keeps its storage and leaves the list.
 */
internal fun purgeDiscardedGroupStorage(
    pending: Set<String>,
    registered: Set<String>,
    remove: (String) -> Boolean,
): Set<String> = pending.filterTo(linkedSetOf()) { id -> id !in registered && !remove(id) }
