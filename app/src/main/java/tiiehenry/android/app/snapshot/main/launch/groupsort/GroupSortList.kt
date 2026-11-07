package tiiehenry.android.app.snapshot.main.launch.groupsort

import tiiehenry.android.app.snapshot.group.ArchiveRoot

/**
 * 排序弹窗的行状态。不变量：每个展开集的 [SortableItem.Member] 行紧跟在其 [SortableItem.Root] 之后，
 * 任何变换前后 [SortableItem.Root] 集合不变。
 */
internal object GroupSortList {

    /** 有展开的分组集时顶层不可拖动；集内成员只在本集内移动。 */
    fun canDrag(items: List<SortableItem>, position: Int): Boolean =
        when (items.getOrNull(position)) {
            is SortableItem.Root -> items.none { it is SortableItem.Root && it.expanded }
            is SortableItem.Member -> true
            null -> false
        }

    fun canMove(items: List<SortableItem>, from: Int, to: Int): Boolean {
        if (from == to) return false
        val a = items.getOrNull(from) ?: return false
        val b = items.getOrNull(to) ?: return false
        return when {
            a is SortableItem.Root && b is SortableItem.Root -> canDrag(items, from)
            a is SortableItem.Member && b is SortableItem.Member -> a.setId == b.setId
            else -> false
        }
    }

    /** 与 `notifyItemMoved(from, to)` 同语义：取出再插入，不是交换两端。 */
    fun move(items: List<SortableItem>, from: Int, to: Int): List<SortableItem> {
        if (!canMove(items, from, to)) return items
        val result = items.toMutableList()
        result.add(to, result.removeAt(from))
        return result
    }

    fun memberOrder(items: List<SortableItem>, setId: String): List<String> =
        items.mapNotNull { row ->
            (row as? SortableItem.Member)?.takeIf { it.setId == setId }?.basename
        }

    fun expand(
        items: List<SortableItem>,
        setId: String,
        members: List<SortableItem.Member>,
    ): List<SortableItem> {
        val index = indexOfSet(items, setId)
        if (index < 0) return items
        val root = items[index] as SortableItem.Root
        if (root.expanded) return items
        val result = items.filterNot { it is SortableItem.Member && it.setId == setId }.toMutableList()
        val at = indexOfSet(result, setId)
        result[at] = root.copy(expanded = true)
        result.addAll(at + 1, members.filter { it.setId == setId })
        return result
    }

    fun collapse(items: List<SortableItem>, setId: String): List<SortableItem> {
        if (indexOfSet(items, setId) < 0) return items
        val result = items.filterNot { it is SortableItem.Member && it.setId == setId }.toMutableList()
        val at = indexOfSet(result, setId)
        result[at] = (result[at] as SortableItem.Root).copy(expanded = false)
        return result
    }

    fun roots(items: List<SortableItem>): List<ArchiveRoot> =
        items.mapNotNull { (it as? SortableItem.Root)?.root }

    private fun indexOfSet(items: List<SortableItem>, setId: String): Int =
        items.indexOfFirst {
            it is SortableItem.Root && (it.root as? ArchiveRoot.Set)?.setId == setId
        }
}
