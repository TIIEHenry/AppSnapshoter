package tiiehenry.android.app.snapshot.main.launch.groupsort

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import tiiehenry.android.app.snapshot.databinding.ItemSortGroupBinding

/** 持有与弹窗同一份行状态；拖拽中不能走 ListAdapter 的异步 diff。 */
class GroupSortAdapter(
    private val onToggleExpand: (Int) -> Unit,
) : RecyclerView.Adapter<GroupSortAdapter.ViewHolder>() {

    var items: List<SortableItem> = emptyList()
        private set

    fun submit(newItems: List<SortableItem>) {
        val old = items
        items = newItems
        DiffUtil.calculateDiff(ItemDiffCallback(old, newItems)).dispatchUpdatesTo(this)
    }

    fun submitMove(newItems: List<SortableItem>, from: Int, to: Int) {
        items = newItems
        notifyItemMoved(from, to)
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemSortGroupBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(items[position], onToggleExpand)
    }

    class ViewHolder(
        private val binding: ItemSortGroupBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: SortableItem, onToggleExpand: (Int) -> Unit) {
            val density = binding.root.resources.displayMetrics.density
            when (item) {
                is SortableItem.Root -> {
                    binding.root.setPadding(
                        (16 * density).toInt(),
                        binding.root.paddingTop,
                        (16 * density).toInt(),
                        binding.root.paddingBottom,
                    )
                    val suffix = when {
                        !item.expandable -> ""
                        item.expanded -> " ▾"
                        else -> " ▸"
                    }
                    binding.tvGroupName.text = item.label + suffix
                    binding.root.setOnClickListener {
                        if (item.expandable) {
                            val pos = bindingAdapterPosition
                            if (pos != RecyclerView.NO_POSITION) onToggleExpand(pos)
                        }
                    }
                }
                is SortableItem.Member -> {
                    binding.root.setPadding(
                        (36 * density).toInt(),
                        binding.root.paddingTop,
                        (16 * density).toInt(),
                        binding.root.paddingBottom,
                    )
                    binding.tvGroupName.text = item.label
                    binding.root.setOnClickListener(null)
                }
            }
        }
    }

    private class ItemDiffCallback(
        private val old: List<SortableItem>,
        private val new: List<SortableItem>,
    ) : DiffUtil.Callback() {
        override fun getOldListSize(): Int = old.size
        override fun getNewListSize(): Int = new.size

        override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
            val oldItem = old[oldItemPosition]
            val newItem = new[newItemPosition]
            return when {
                oldItem is SortableItem.Root && newItem is SortableItem.Root ->
                    oldItem.root == newItem.root
                oldItem is SortableItem.Member && newItem is SortableItem.Member ->
                    oldItem.setId == newItem.setId && oldItem.basename == newItem.basename
                else -> false
            }
        }

        override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
            old[oldItemPosition] == new[newItemPosition]
    }
}
