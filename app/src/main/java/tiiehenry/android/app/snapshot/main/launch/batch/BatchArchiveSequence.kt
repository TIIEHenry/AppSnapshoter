package tiiehenry.android.app.snapshot.main.launch.batch

import tiiehenry.android.app.snapshot.group.PackageOpGuard
import java.util.concurrent.atomic.AtomicBoolean

/** 一项的包级锁键：存档目录与 [tiiehenry.android.app.snapshot.group.appOpKey]。 */
internal data class ItemPackageOp(val packageDir: String, val appKey: String)

/**
 * 分组批量存档的逐项推进。调用方已持有全局批处理锁。
 *
 * 每项先取包级锁，取不到就记 [onBusy] 并跳过；取到后交给 [startSnapshot]，锁只在它的
 * `onFinish` 里释放，所以 [startSnapshot] 必须对每次启动回调 `onFinish`，作用域已取消时也一样
 * （见 `launchWithFinish`）。同一次启动的重复 `onFinish` 被忽略，不会开出第二条推进链。
 * [isCancelled] 在每项开始前检查。全部结束或被取消时，先 [endBatch] 再 [onFinished]，恰好一次。
 */
internal fun <T> archiveSequentially(
    items: List<T>,
    guard: PackageOpGuard,
    packageOp: (T) -> ItemPackageOp,
    isCancelled: () -> Boolean,
    onItem: (index: Int, item: T) -> Unit,
    onBusy: (item: T) -> Unit,
    startSnapshot: (item: T, onFinish: () -> Unit) -> Unit,
    endBatch: () -> Unit,
    onFinished: (cancelled: Boolean) -> Unit,
) {
    fun step(from: Int) {
        var index = from
        while (true) {
            if (isCancelled() || index >= items.size) {
                endBatch()
                onFinished(index < items.size)
                return
            }
            val item = items[index]
            onItem(index, item)
            val op = packageOp(item)
            if (guard.tryBeginPackageOpWhileBatch(op.packageDir, op.appKey)) {
                val finished = AtomicBoolean(false)
                val current = index
                startSnapshot(item) {
                    if (finished.compareAndSet(false, true)) {
                        guard.endPackageOp(op.packageDir, op.appKey)
                        step(current + 1)
                    }
                }
                return
            }
            onBusy(item)
            index++
        }
    }
    step(0)
}
