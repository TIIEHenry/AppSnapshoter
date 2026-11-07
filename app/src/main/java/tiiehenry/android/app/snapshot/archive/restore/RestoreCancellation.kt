package tiiehenry.android.app.snapshot.archive.restore

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import tiiehenry.android.app.snapshot.archive.make.TaskSession

/** 改写起点之前被取消：目标应用的 APK、数据、权限和 SSAID 都没有动过。 */
class RestoreCancelledException(message: String) : CancellationException(message)

/** 强制取消中断了已开始改写的恢复。[replaced] 已替换，[notReplaced] 保持原样；没有写恢复记录。 */
class PartialRestoreException(
    message: String,
    val replaced: List<String>,
    val notReplaced: List<String>,
) : Exception(message) {
    /** 批处理失败名单的详情直接显示 `toString()`，这里只给用户文案。 */
    override fun toString(): String = message.orEmpty()
}

internal class RestoreStep(val name: String, val run: suspend () -> Unit)

/**
 * 在改写起点（预检已通过、强停之前）执行 [rewrite]。起点之前的任何取消都使恢复中止且不改动目标；
 * 起点之后到恢复记录写完整段不可被协程取消，用户取消只经 [session] 传入。
 */
internal suspend fun <T> rewriteFromStart(
    session: TaskSession,
    cancelledMessage: () -> String,
    rewrite: suspend () -> T,
): T {
    currentCoroutineContext().ensureActive()
    if (session.isCancelled) throw RestoreCancelledException(cancelledMessage())
    return withContext(NonCancellable) { rewrite() }
}

/**
 * 逐项替换。强制取消后不再开始下一项；正在进行的那一项被中断而失败时同样归为部分恢复，
 * 它的目标由解压端保持原样。普通取消不影响这里，当前应用照常做完。
 */
internal suspend fun runRestoreSteps(
    steps: List<RestoreStep>,
    session: TaskSession,
    onStep: suspend (index: Int, step: RestoreStep) -> Unit,
    partial: (replaced: List<String>, notReplaced: List<String>) -> PartialRestoreException,
) {
    val replaced = mutableListOf<String>()
    for ((index, step) in steps.withIndex()) {
        val remaining = { steps.subList(index, steps.size).map { it.name } }
        if (session.isForceCancelled) throw partial(replaced.toList(), remaining())
        onStep(index, step)
        try {
            step.run()
        } catch (e: Exception) {
            if (session.isForceCancelled) throw partial(replaced.toList(), remaining()).apply { addSuppressed(e) }
            throw e
        }
        replaced += step.name
    }
}
