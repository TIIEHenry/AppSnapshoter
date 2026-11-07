package tiiehenry.android.app.snapshot.main.launch.group

/**
 * 用户下拉框的目标 userId。用户列表在 IO 线程异步返回，目录导入可能早于或晚于它，
 * 两边谁后到都要落到同一个 userId，不能被列表返回时的旧值或默认第 0 项覆盖。
 */
internal class PendingUserSelection(initialUserId: Int? = null) {
    var userId: Int? = initialUserId
        private set
    private var userIds: List<Int>? = null

    /** 用户列表返回；返回应选中的下标，null 表示保持适配器默认。 */
    fun onUsersLoaded(ids: List<Int>): Int? {
        userIds = ids
        return indexOfPending()
    }

    /** 从所选目录的 group.json 读到 userId；列表未返回时返回 null，等 [onUsersLoaded] 再选。 */
    fun onImported(importedUserId: Int): Int? {
        userId = importedUserId
        return indexOfPending()
    }

    /** 保存时的 userId：列表可用时以下拉框为准，否则退回导入或初始值。 */
    fun resolve(selectedIndex: Int): Int? {
        val ids = userIds
        if (ids != null && selectedIndex in ids.indices) return ids[selectedIndex]
        return userId
    }

    private fun indexOfPending(): Int? {
        val target = userId ?: return null
        return userIds?.indexOf(target)?.takeIf { it >= 0 }
    }
}
