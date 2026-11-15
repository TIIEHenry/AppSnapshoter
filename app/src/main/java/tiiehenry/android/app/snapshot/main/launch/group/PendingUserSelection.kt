package tiiehenry.android.app.snapshot.main.launch.group

import tiiehenry.android.snapshot.app.UserInfoHide

/**
 * 用户下拉框的目标 userId。用户列表在 IO 线程异步返回，目录导入可能早于或晚于它，
 * 两边谁后到都要落到同一个 userId。目标不在本机列表里时追加补项，不能改成第 0 项。
 */
internal class PendingUserSelection(initialUserId: Int? = null) {
    var userId: Int? = initialUserId
        private set

    private var knownIds: List<Int>? = null

    /** 含补项的候选 id。列表还没到时为 null。 */
    val candidateIds: List<Int>?
        get() {
            val ids = knownIds ?: return null
            val target = userId
            if (target != null && target !in ids) return ids + target
            return ids
        }

    /** 用户列表返回；返回应选中的下标，null 表示没有待定目标。 */
    fun onUsersLoaded(ids: List<Int>): Int? {
        knownIds = ids
        return indexOfPending()
    }

    /** 从所选目录的 group.json 读到 userId；列表未返回时返回 null，等 [onUsersLoaded] 再选。 */
    fun onImported(importedUserId: Int): Int? {
        userId = importedUserId
        return indexOfPending()
    }

    /**
     * 保存时的 userId。列表可用时以下拉框为准，补项解回原来的 userId；
     * 列表还没到时退回导入或初始值。
     */
    fun resolve(selectedIndex: Int): Int? {
        val ids = candidateIds
        if (ids != null && selectedIndex in ids.indices) return ids[selectedIndex]
        return userId
    }

    fun spinnerLabels(
        users: List<UserInfoHide>,
        missingLabel: (Int) -> String,
    ): Array<String>? {
        val ids = candidateIds ?: return null
        return ids.map { id ->
            val user = users.find { it.id == id }
            if (user != null) "${user.name} (${user.id})" else missingLabel(id)
        }.toTypedArray()
    }

    private fun indexOfPending(): Int? {
        val ids = candidateIds ?: return null
        val target = userId ?: return null
        val index = ids.indexOf(target)
        return index.takeIf { it >= 0 }
    }
}
