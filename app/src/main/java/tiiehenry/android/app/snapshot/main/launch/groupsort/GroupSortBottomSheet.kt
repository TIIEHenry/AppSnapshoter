package tiiehenry.android.app.snapshot.main.launch.groupsort

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.fragment.app.activityViewModels
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.SingletonViewModelFactory
import tiiehenry.android.app.snapshot.SnapshotApp
import tiiehenry.android.app.snapshot.SnapshotViewModel
import tiiehenry.android.app.snapshot.config.GlobalConfig
import tiiehenry.android.app.snapshot.databinding.BottomSheetGroupSortBinding
import tiiehenry.android.app.snapshot.group.ArchiveRoot
import tiiehenry.android.app.snapshot.repository.ArchiveListProjector
import tiiehenry.android.app.snapshot.repository.GroupSetMembership

/**
 * 两级排序：顶层只重排 [archiveRoots]；展开集后只重排该集 basename [groupOrder]。
 * 有展开的分组集时顶层不可拖动（见 [GroupSortList]）。
 * 禁止写 [GlobalConfig.groups] 为可见 ID。
 */
class GroupSortBottomSheet : BottomSheetDialogFragment() {

    private var _binding: BottomSheetGroupSortBinding? = null
    private val binding get() = _binding!!
    private val snapshotViewModel: SnapshotViewModel by activityViewModels {
        SingletonViewModelFactory(SnapshotApp.getViewModel())
    }
    private lateinit var adapter: GroupSortAdapter
    /** 集内顺序暂存：展开后拖动写入，折叠后仍保留直至保存 */
    private val pendingMemberOrders = mutableMapOf<String, List<String>>()
    private var onSortSavedListener: (() -> Unit)? = null

    fun setOnSortSavedListener(listener: () -> Unit) {
        onSortSavedListener = listener
    }

    override fun getTheme(): Int = R.style.ThemeOverlay_AppSnapshot_BottomSheet

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = BottomSheetGroupSortBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.btnSave.apply {
            backgroundTintList = null
            setBackgroundResource(R.drawable.bg_button_filled_primary)
            setTextColor(ContextCompat.getColor(requireContext(), R.color.on_primary))
        }

        setupRecyclerView()
        loadItems()

        binding.btnCancel.setOnClickListener { dismiss() }
        binding.btnSave.setOnClickListener {
            saveSortOrder()
            onSortSavedListener?.invoke()
            dismiss()
        }
    }

    private fun setupRecyclerView() {
        binding.rvGroups.layoutManager = LinearLayoutManager(requireContext())
        adapter = GroupSortAdapter(onToggleExpand = { position -> toggleExpand(position) })
        binding.rvGroups.adapter = adapter

        val itemTouchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN,
            0,
        ) {
            override fun getDragDirs(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
            ): Int {
                val position = viewHolder.bindingAdapterPosition
                if (position == RecyclerView.NO_POSITION) return 0
                return if (GroupSortList.canDrag(adapter.items, position)) {
                    super.getDragDirs(recyclerView, viewHolder)
                } else {
                    0
                }
            }

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder,
            ): Boolean {
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
                if (!GroupSortList.canMove(adapter.items, from, to)) return false
                val moved = GroupSortList.move(adapter.items, from, to)
                adapter.submitMove(moved, from, to)
                (moved[to] as? SortableItem.Member)?.let { member ->
                    pendingMemberOrders[member.setId] = GroupSortList.memberOrder(moved, member.setId)
                }
                return true
            }

            override fun canDropOver(
                recyclerView: RecyclerView,
                current: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder,
            ): Boolean {
                val from = current.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
                return GroupSortList.canMove(adapter.items, from, to)
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}
            override fun isLongPressDragEnabled(): Boolean = true
            override fun isItemViewSwipeEnabled(): Boolean = false
        })
        itemTouchHelper.attachToRecyclerView(binding.rvGroups)
    }

    private fun loadItems() {
        val groupsById = snapshotViewModel.groupList.value.orEmpty().associateBy { it.id }
        val setsById = snapshotViewModel.groupSetList.value.orEmpty().associateBy { it.id }
        val items = mutableListOf<SortableItem>()
        for (root in GlobalConfig.archiveRoots) {
            when (root) {
                is ArchiveRoot.Set -> {
                    val set = setsById[root.setId]
                    items += SortableItem.Root(
                        root = root,
                        label = getString(R.string.group_sort_set_label, set?.name ?: root.setId),
                        expandable = true,
                        expanded = false,
                    )
                }
                is ArchiveRoot.Group -> {
                    items += SortableItem.Root(
                        root = root,
                        label = groupsById[root.groupId]?.name ?: root.groupId,
                        expandable = false,
                        expanded = false,
                    )
                }
            }
        }
        adapter.submit(items)
    }

    private fun toggleExpand(position: Int) {
        val items = adapter.items
        val item = items.getOrNull(position) as? SortableItem.Root ?: return
        if (!item.expandable || item.root !is ArchiveRoot.Set) return
        val setId = item.root.setId
        if (item.expanded) {
            pendingMemberOrders[setId] = GroupSortList.memberOrder(items, setId)
            adapter.submit(GroupSortList.collapse(items, setId))
        } else {
            val set = snapshotViewModel.resolveGroupSet(setId) ?: return
            val members = snapshotViewModel.groupList.value.orEmpty().filter {
                GroupSetMembership.isMemberOf(it.path, set.path)
            }
            val ordered = ArchiveListProjector.orderGroups(
                pendingMemberOrders[setId] ?: set.groupOrder,
                members.map { ArchiveListProjector.GroupSnap(it.id, it.path) },
            )
            val memberRows = ordered.map { snap ->
                val group = members.first { it.id == snap.id }
                SortableItem.Member(
                    setId = setId,
                    basename = GroupSetMembership.basename(group.path),
                    label = group.name,
                )
            }
            adapter.submit(GroupSortList.expand(items, setId, memberRows))
        }
    }

    private fun saveSortOrder() {
        val items = adapter.items
        for (setId in items.mapNotNull { (it as? SortableItem.Member)?.setId }.toSet()) {
            pendingMemberOrders[setId] = GroupSortList.memberOrder(items, setId)
        }
        val roots = GroupSortList.roots(items)
        val memberOrders = pendingMemberOrders.toMap()
        snapshotViewModel.saveArchiveRootsOrder(roots) {
            for ((setId, basenames) in memberOrders) {
                if (basenames.isNotEmpty()) {
                    snapshotViewModel.saveGroupSetOrder(setId, basenames)
                }
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val TAG = "GroupSortBottomSheet"
        fun newInstance(): GroupSortBottomSheet = GroupSortBottomSheet()
    }
}

sealed class SortableItem {
    data class Root(
        val root: ArchiveRoot,
        val label: String,
        val expandable: Boolean,
        val expanded: Boolean,
    ) : SortableItem()

    data class Member(
        val setId: String,
        val basename: String,
        val label: String,
    ) : SortableItem()
}
