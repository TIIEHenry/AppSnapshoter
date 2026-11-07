package tiiehenry.android.app.snapshot

import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 进程级 root 会话：判断 root、首次判定为 root 时请求绑定 Root 服务、连接成功后补跑一次性任务。
 *
 * - [check] 阻塞到 su 授权返回或 shell 超时，不得在主线程调用；[bindRootService] 由构造方负责投递到主线程。
 * - 判定结果不缓存：拒绝 root 后再次 [check]（例如检查弹窗里点重试）会重新判断，并在这时补绑定和补跑任务。
 * - [afterConnection] 返回 true 才算完成，之后本进程不再执行；返回 false 或抛错时下一次 [check] 重试。
 */
class RootSession(
    private val isRoot: () -> Boolean,
    private val bindRootService: () -> Unit,
    private val waitForConnection: () -> Boolean,
    private val afterConnection: () -> Boolean,
    private val background: (Runnable) -> Unit = { Thread(it, "root-session").start() },
    private val onError: (String, Throwable) -> Unit = { message, error -> Log.w(TAG, message, error) },
) {
    private val bindRequested = AtomicBoolean(false)
    private val afterConnectionRunning = AtomicBoolean(false)

    @Volatile
    var afterConnectionDone: Boolean = false
        private set

    fun check(): Boolean {
        if (!isRoot()) return false
        if (bindRequested.compareAndSet(false, true)) bindRootService()
        scheduleAfterConnection()
        return true
    }

    fun checkInBackground() {
        background(Runnable {
            try {
                check()
            } catch (e: Exception) {
                onError("root check failed", e)
            }
        })
    }

    private fun scheduleAfterConnection() {
        if (afterConnectionDone || !afterConnectionRunning.compareAndSet(false, true)) return
        background(Runnable {
            try {
                if (waitForConnection() && afterConnection()) {
                    afterConnectionDone = true
                }
            } catch (e: Exception) {
                onError("post-connection task failed", e)
            } finally {
                afterConnectionRunning.set(false)
            }
        })
    }

    private companion object {
        const val TAG = "RootSession"
    }
}
