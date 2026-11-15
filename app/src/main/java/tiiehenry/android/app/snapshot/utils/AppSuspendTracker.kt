package tiiehenry.android.app.snapshot.utils

import com.tencent.mmkv.MMKV

/**
 * 持久化记录由快照流程挂起、尚未成功解冻的应用，用于进程异常退出后的兜底恢复。
 */
object AppSuspendTracker {

    private const val MMKV_KEY = "pending_unsuspend_packages"

    /** 同进程的读改写必须串行，否则后写的整集合会盖掉先写的。做法同 [tiiehenry.android.app.snapshot.external.ExternalAccessStore.update]。 */
    private val lock = Any()

    private fun mmkv(): MMKV = MMKV.defaultMMKV()

    private fun entryKey(packageName: String, userId: Int): String = "$packageName@$userId"

    private fun readEntries(): Set<String> =
        mmkv().decodeStringSet(MMKV_KEY, emptySet())?.toSet() ?: emptySet()

    private fun writeEntries(values: Set<String>) {
        mmkv().encode(MMKV_KEY, values)
    }

    fun parseEntry(entry: String): Pair<String, Int>? {
        val separator = entry.lastIndexOf('@')
        if (separator <= 0 || separator >= entry.length - 1) return null
        val packageName = entry.substring(0, separator)
        val userId = entry.substring(separator + 1).toIntOrNull() ?: return null
        return packageName to userId
    }

    fun isTracked(packageName: String, userId: Int): Boolean = synchronized(lock) {
        readEntries().contains(entryKey(packageName, userId))
    }

    fun markSuspended(packageName: String, userId: Int) {
        val key = entryKey(packageName, userId)
        synchronized(lock) {
            updatePendingSet(::readEntries, ::writeEntries) { it.add(key) }
        }
    }

    fun markReleased(packageName: String, userId: Int) {
        val key = entryKey(packageName, userId)
        synchronized(lock) {
            updatePendingSet(::readEntries, ::writeEntries) { it.remove(key) }
        }
    }

    fun pendingEntries(): List<Pair<String, Int>> = synchronized(lock) {
        readEntries().mapNotNull { parseEntry(it) }
    }
}

/**
 * 读出时复制集合、改副本、再整集合写回。本身不加锁，由 [AppSuspendTracker] 在进程级锁里调用。
 * [betweenReadAndWrite] 只给单测在读和写之间让出线程，用来复现没有锁时的丢失。
 * [edit] 返回 true 才写回；集合没有变化时不写。
 */
internal fun updatePendingSet(
    read: () -> Set<String>,
    write: (Set<String>) -> Unit,
    betweenReadAndWrite: () -> Unit = {},
    edit: (MutableSet<String>) -> Boolean,
) {
    val current = read().toMutableSet()
    betweenReadAndWrite()
    if (edit(current)) write(current.toSet())
}
