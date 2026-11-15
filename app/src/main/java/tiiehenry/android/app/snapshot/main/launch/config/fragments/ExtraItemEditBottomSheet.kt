package tiiehenry.android.app.snapshot.main.launch.config.fragments

import android.app.Dialog
import android.os.Bundle
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.PopupMenu
import androidx.core.view.isVisible
import com.google.android.material.R as MaterialR
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.chip.Chip
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.archive.extraItemNamesConflict
import tiiehenry.android.app.snapshot.config.ExtraCompressItem
import tiiehenry.android.app.snapshot.databinding.BottomSheetExtraItemEditBinding
import tiiehenry.android.snapshot.provider.filesystem.ExtraItemTargets

/**
 * 额外项目编辑 BottomSheetDialogFragment
 * 用于编辑额外项目的名称、路径和排除模式
 */
class ExtraItemEditBottomSheet : BottomSheetDialogFragment() {

    private var _binding: BottomSheetExtraItemEditBinding? = null
    private val binding get() = _binding!!

    private var itemName: String = ""
    private var itemPath: String = ""
    private var excludePatterns: MutableList<String> = mutableListOf()
    private var packageName: String = ""
    private var userId: Int = 0
    private var isEditMode: Boolean = false
    private var originalEnabled: Boolean = true

    private var onItemConfirmedListener: ((ExtraCompressItem) -> Unit)? = null

    companion object {
        private const val ARG_NAME = "name"
        private const val ARG_PATH = "path"
        private const val ARG_EXCLUDES = "excludes"
        private const val ARG_PACKAGE_NAME = "package_name"
        private const val ARG_USER_ID = "user_id"
        private const val ARG_EDIT_MODE = "edit_mode"
        private const val ARG_ENABLED = "enabled"

        /**
         * 创建编辑额外项目实例
         * @param item 要编辑的额外项目（新建时传 null）
         * @param packageName 应用包名（决定文件选择器可浏览的应用私有目录）
         * @param userId 分组用户 ID（决定共享存储与私有目录的用户）
         */
        fun newInstance(
            item: ExtraCompressItem? = null,
            packageName: String = "",
            userId: Int = 0,
        ): ExtraItemEditBottomSheet {
            return ExtraItemEditBottomSheet().apply {
                arguments = Bundle().apply {
                    item?.let {
                        putString(ARG_NAME, it.name)
                        putString(ARG_PATH, it.path)
                        putStringArrayList(
                            ARG_EXCLUDES, ArrayList(it.excludePatterns)
                        )
                        putBoolean(ARG_EDIT_MODE, true)
                        putBoolean(ARG_ENABLED, it.isEnabled)
                    }
                    putString(ARG_PACKAGE_NAME, packageName)
                    putInt(ARG_USER_ID, userId)
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        arguments?.let {
            itemName = it.getString(ARG_NAME, "")
            itemPath = it.getString(ARG_PATH, "")
            excludePatterns = it.getStringArrayList(ARG_EXCLUDES)?.toMutableList() ?: mutableListOf()
            packageName = it.getString(ARG_PACKAGE_NAME, "")
            userId = it.getInt(ARG_USER_ID, 0)
            isEditMode = it.getBoolean(ARG_EDIT_MODE, false)
            originalEnabled = it.getBoolean(ARG_ENABLED, true)
        }
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        return BottomSheetDialog(requireContext(), theme)
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = BottomSheetExtraItemEditBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        initViews()
        loadData()
    }

    private fun initViews() {
        // 设置标题
        binding.tvTitle.text = if (isEditMode) {
            getString(R.string.extra_item_edit_title)
        } else {
            getString(R.string.extra_item_add_title)
        }

        // 关闭按钮
        binding.btnClose.setOnClickListener {
            dismiss()
        }

        // 路径输入框的文件夹图标点击事件 - 打开文件选择器
        binding.tilPath.setEndIconOnClickListener {
            showFilePicker()
        }

        // 添加排除模式按钮
        binding.btnAddExclude.setOnClickListener {
            showAddExcludeDialog()
        }

        // 确认按钮
        binding.btnConfirm.setOnClickListener {
            confirmEdit()
        }
    }

    private fun loadData() {
        binding.etName.setText(itemName)
        binding.etPath.setText(itemPath)
        if (itemPath.isNotEmpty()) binding.tilPath.error = pathError(itemName, itemPath)
        refreshExcludesDisplay()
    }

    /**
     * 先选浏览根（共享存储 / 本应用私有目录），再打开文件选择器
     */
    private fun showFilePicker() {
        val roots = extraItemBrowseRoots(packageName)
        if (roots.size == 1) {
            openFilePicker(roots.first().path(userId, packageName))
            return
        }
        val anchor = binding.tilPath.findViewById<View>(MaterialR.id.text_input_end_icon)
            ?: binding.tilPath
        PopupMenu(requireContext(), anchor).apply {
            roots.forEachIndexed { index, root ->
                menu.add(0, index, index, getString(browseRootLabel(root)))
            }
            setOnMenuItemClickListener { item ->
                openFilePicker(roots[item.itemId].path(userId, packageName))
                true
            }
            show()
        }
    }

    private fun browseRootLabel(root: ExtraItemBrowseRoot): Int = when (root) {
        ExtraItemBrowseRoot.SHARED_STORAGE -> R.string.extra_item_browse_shared_storage
        ExtraItemBrowseRoot.APP_DATA -> R.string.archive_data_type_user
        ExtraItemBrowseRoot.APP_DE_DATA -> R.string.archive_data_type_user_de
    }

    private fun openFilePicker(browseRootPath: String) {
        val filePicker = FilePickerBottomSheet.newInstance(
            rootPath = browseRootPath
        )

        filePicker.setOnFilesSelectedListener { selectedFiles ->
            val views = _binding ?: return@setOnFilesSelectedListener
            val first = selectedFiles.firstOrNull() ?: return@setOnFilesSelectedListener
            val selectedPath = filePickerResolve(browseRootPath, first)
            views.etPath.setText(selectedPath)

            // 如果名称为空，则自动填入文件名
            if (views.etName.text.toString().trim().isEmpty()) {
                views.etName.setText(selectedPath.substringAfterLast('/'))
            }
            views.tilPath.error = pathError(views.etName.text.toString().trim(), selectedPath)
        }

        filePicker.show(parentFragmentManager, "file_picker")
    }

    /**
     * 显示添加排除模式对话框
     */
    private fun showAddExcludeDialog() {
        val bottomSheet = ExtraExcludePatternBottomSheet.newInstance(
            excludePatterns = excludePatterns,
            rootPath = binding.etPath.text.toString().trim(),
            packageName = packageName,
            userId = userId
        )

        bottomSheet.setOnPatternsConfirmedListener { patterns ->
            excludePatterns = patterns.toMutableList()
            refreshExcludesDisplay()
        }

        bottomSheet.show(parentFragmentManager, "exclude_pattern_bottom_sheet")
    }

    /**
     * 刷新排除模式显示
     */
    private fun refreshExcludesDisplay() {
        binding.chipGroupExcludes.removeAllViews()

        for (pattern in excludePatterns) {
            val chip = Chip(
                ContextThemeWrapper(
                    requireContext(), R.style.Widget_AppSnapshot_Chip_Filter
                )
            ).apply {
                text = pattern
                isCloseIconVisible = true
                isCheckable = false
                setOnCloseIconClickListener {
                    excludePatterns.remove(pattern)
                    refreshExcludesDisplay()
                }
            }
            binding.chipGroupExcludes.addView(chip)
        }

        binding.chipGroupExcludes.isVisible = excludePatterns.isNotEmpty()
    }

    /**
     * 确认编辑
     */
    private fun confirmEdit() {
        val name = binding.etName.text.toString().trim()
        val path = binding.etPath.text.toString().trim()

        if (name.isEmpty()) {
            binding.tilName.error = getString(R.string.error_enter_name)
            return
        }
        if (extraItemNamesConflict(listOf(name))) {
            binding.tilName.error = getString(R.string.extra_item_name_reserved)
            return
        }
        binding.tilName.error = null

        if (path.isEmpty()) {
            binding.tilPath.error = getString(R.string.error_enter_path)
            return
        }
        pathError(name, path)?.let {
            binding.tilPath.error = it
            return
        }
        binding.tilPath.error = null

        val item = confirmedExtraCompressItem(
            name,
            path,
            excludePatterns,
            isEditMode,
            originalEnabled
        )

        onItemConfirmedListener?.invoke(item)
        dismiss()
    }

    private fun pathError(name: String, path: String): String? =
        if (extraItemPathAllowed(path, userId, packageName)) null
        else getString(R.string.extra_item_path_not_allowed, name, path)

    /**
     * 设置确认回调
     */
    fun setOnItemConfirmedListener(listener: (ExtraCompressItem) -> Unit) {
        onItemConfirmedListener = listener
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}

/**
 * 文件选择器可浏览的根。只取 `docs/decisions/extra-item-restore-target.md` 允许域里的三处：
 * 分组用户的共享存储、本应用的 `user` 与 `user_de` 私有目录。根内哪些子路径可保存由该决策的校验函数决定。
 */
internal enum class ExtraItemBrowseRoot {
    SHARED_STORAGE,
    APP_DATA,
    APP_DE_DATA;

    fun path(userId: Int, packageName: String): String = when (this) {
        SHARED_STORAGE -> "/storage/emulated/$userId"
        APP_DATA -> "/data/user/$userId/$packageName"
        APP_DE_DATA -> "/data/user_de/$userId/$packageName"
    }
}

/** 编辑时没有存档目录，路径是否为存档目录的祖先留给制作时判断。 */
internal fun extraItemPathAllowed(path: String, userId: Int, packageName: String): Boolean =
    ExtraItemTargets.check(path, userId, packageName) == null

internal fun extraItemBrowseRoots(packageName: String): List<ExtraItemBrowseRoot> =
    if (packageName.isBlank()) {
        listOf(ExtraItemBrowseRoot.SHARED_STORAGE)
    } else {
        ExtraItemBrowseRoot.entries
    }

internal fun confirmedExtraCompressItem(
    name: String,
    path: String,
    excludePatterns: List<String>,
    isEditMode: Boolean,
    originalEnabled: Boolean
): ExtraCompressItem {
    val enabled = if (isEditMode) originalEnabled else true
    return ExtraCompressItem(name, path, excludePatterns, enabled)
}
