package tiiehenry.android.app.snapshot.main.launch.popup

/**
 * @param above 菜单放在锚点上方
 * @param listHeight 快照列表的固定高度；null 表示按内容自适应
 * @param height 菜单总高度
 */
internal data class PopupPlacement(val above: Boolean, val listHeight: Int?, val height: Int)

/**
 * 下方放得下就向下；否则朝空间较大的一侧，那一侧也放不下时只压缩列表（不低于 [minListHeight]，
 * 也不高于列表本身），按钮区保持完整。
 */
internal fun placePopup(
    contentHeight: Int,
    listHeight: Int,
    spaceAbove: Int,
    spaceBelow: Int,
    minListHeight: Int,
): PopupPlacement {
    if (contentHeight <= spaceBelow) return PopupPlacement(above = false, listHeight = null, height = contentHeight)
    val above = spaceAbove > spaceBelow
    val space = maxOf(spaceAbove, spaceBelow)
    if (contentHeight <= space) return PopupPlacement(above, listHeight = null, height = contentHeight)
    val chrome = contentHeight - listHeight
    val list = (space - chrome).coerceAtLeast(minListHeight).coerceAtMost(listHeight).coerceAtLeast(0)
    return PopupPlacement(above, listHeight = list, height = chrome + list)
}
