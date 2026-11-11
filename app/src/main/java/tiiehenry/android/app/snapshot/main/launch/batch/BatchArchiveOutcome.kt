package tiiehenry.android.app.snapshot.main.launch.batch

/** 分组批量存档结束时结果框和提示要显示的内容。 */
internal data class BatchArchiveOutcome(
    val cancelled: Boolean,
    val succeeded: Int,
    val failed: Int,
    /** 既没成功也没失败的应用：没开始的，以及被强制取消、按未创建处理的那一个（AS-25.1）。 */
    val unfinished: Int,
) {
    val finished: Int get() = succeeded + failed
}

/**
 * 用户点过取消就是「已中止」，和批量恢复一致；只看 [stoppedEarly] 不够：取消落在最后一个应用上时
 * 推进链已走到末尾，被中断的那一项又不进任何名单。
 */
internal fun batchArchiveOutcome(
    total: Int,
    succeeded: Int,
    failed: Int,
    stoppedEarly: Boolean,
    cancelRequested: Boolean,
): BatchArchiveOutcome = BatchArchiveOutcome(
    cancelled = stoppedEarly || cancelRequested,
    succeeded = succeeded,
    failed = failed,
    unfinished = (total - succeeded - failed).coerceAtLeast(0),
)
