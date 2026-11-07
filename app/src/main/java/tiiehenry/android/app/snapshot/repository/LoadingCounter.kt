package tiiehenry.android.app.snapshot.repository

/**
 * 加载态的唯一所有者：进入加一、离开减一，计数大于零即在加载。
 * 只在 0 与 1 之间跨越时发布，发布在锁内进行，所以发布顺序与计数变化一致。
 * 入口一律经 [track] 进出，不在调用点手写真假；前置步骤抛错或协程取消时 finally 照样减一。
 */
class LoadingCounter(private val publish: (Boolean) -> Unit) {
    private val lock = Any()
    private var active = 0

    val isLoading: Boolean
        get() = synchronized(lock) { active > 0 }

    fun enter() {
        synchronized(lock) {
            active++
            if (active == 1) publish(true)
        }
    }

    fun exit() {
        synchronized(lock) {
            check(active > 0) { "exit without enter" }
            active--
            if (active == 0) publish(false)
        }
    }

    inline fun <T> track(block: () -> T): T {
        enter()
        try {
            return block()
        } finally {
            exit()
        }
    }
}
