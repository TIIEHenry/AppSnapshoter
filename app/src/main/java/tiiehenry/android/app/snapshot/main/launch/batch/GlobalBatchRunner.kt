package tiiehenry.android.app.snapshot.main.launch.batch

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 启动已取得全局锁的批处理。调用方在 launch 之前取锁，所以用 ATOMIC 启动：[scope] 在启动前
 * 已取消时 [body] 不执行，但 finally 仍会走到。[endBatch] 必须在 finally 的第一个挂起点之前执行：
 * 作用域已取消时 `withContext` 一进入就抛 CancellationException，放在里面就永远不释放。
 * [onFinished] 在 [mainDispatcher] 上不可取消地执行一次，正常、异常、取消、未启动都会走到。
 */
@OptIn(DelicateCoroutinesApi::class)
internal fun launchGlobalBatch(
    scope: CoroutineScope,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    endBatch: () -> Unit,
    onFinished: () -> Unit,
    mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    body: suspend CoroutineScope.() -> Unit,
): Job = scope.launch(dispatcher, start = CoroutineStart.ATOMIC) {
    try {
        if (isActive) body()
    } finally {
        endBatch()
        withContext(NonCancellable + mainDispatcher) { onFinished() }
    }
}
