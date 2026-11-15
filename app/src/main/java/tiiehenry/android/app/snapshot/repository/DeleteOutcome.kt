package tiiehenry.android.app.snapshot.repository

/** 删除分组或分组集的结果。忙和失败分开，界面不要把占用说成删除失败。 */
enum class DeleteOutcome {
    Success,
    Failed,
    Busy,
}
