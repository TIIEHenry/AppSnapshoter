package tiiehenry.android.app.snapshot.repository

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

/**
 * 刷新请求只复用「在请求之后才开始」的那轮重载。请求到达时已在进行的重载可能在调用方写盘之前
 * 就读过盘，它的结果不能回答这次请求。
 */
internal class ReloadGenerations {
    private val started = AtomicLong()

    @Volatile
    private var completed = 0L

    /** 请求进入时、等锁之前取。 */
    fun ticket(): Long = started.get()

    /** 重载开始、读盘之前调用；只能在重载锁内。 */
    fun begin(): Long = started.incrementAndGet()

    /** 重载成功结束后调用；只能在重载锁内。失败的重载不调用，不能回答任何请求。 */
    fun complete(generation: Long) {
        completed = generation
    }

    fun answers(ticket: Long): Boolean = completed > ticket
}

/**
 * 在 [lock] 内执行 [reload]，除非本次调用之后开始的某轮重载已经成功结束；两种情况都在锁内返回 [current]。
 * [reload] 自己负责调用 [ReloadGenerations.begin] 与 [ReloadGenerations.complete]。
 */
internal suspend fun <T> reloadCoalesced(
    lock: Mutex,
    generations: ReloadGenerations,
    reload: suspend () -> Unit,
    current: () -> T,
): T {
    val ticket = generations.ticket()
    return lock.withLock {
        if (!generations.answers(ticket)) reload()
        current()
    }
}
